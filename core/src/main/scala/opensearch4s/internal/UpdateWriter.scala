package opensearch4s.internal

import com.github.plokhotnyuk.jsoniter_scala.core.JsonWriter

import opensearch4s.Script
import opensearch4s.internal.JsonOut.*

private[opensearch4s] enum Change:
  case Set(path: List[String], value: Encoded)
  case Unset(path: List[String])
  case Increment(path: List[String], by: Encoded, sum: Sum)
  case Append(path: List[String], value: Encoded)
  case Remove(path: List[String], value: Encoded)
  case Run(script: Script)

  def changesInside(outer: List[String]): Boolean =
    this match
      case Set(path, _)          => path.startsWith(outer)
      case Unset(path)           => path.startsWith(outer)
      case Increment(path, _, _) => path.startsWith(outer)
      case Append(path, _)       => path.startsWith(outer)
      case Remove(path, _)       => path.startsWith(outer)
      case Run(_)                => true

private[opensearch4s] enum Sum:
  case Whole(box: String)
  case Binary, Decimal

private[opensearch4s] object Sum:
  def of(mapping: String): Sum =
    mapping match
      case "long"                            => Whole("Long")
      case "integer"                         => Whole("Integer")
      case "short"                           => Whole("Short")
      case "byte"                            => Whole("Byte")
      case "double" | "float" | "half_float" => Binary
      case _                                 => Decimal

private[opensearch4s] object UpdateWriter:
  private val CopyFunction =
    "def opensearch4sCopy(def value) { " +
      "if (value instanceof Map) { def copy = new LinkedHashMap(); for (entry in value.entrySet()) { copy.put(entry.getKey(), opensearch4sCopy(entry.getValue())); } return copy; } " +
      "if (value instanceof List) { def copy = new ArrayList(); for (item in value) { copy.add(opensearch4sCopy(item)); } return copy; } " +
      "return value; } "

  private val WholeFunction =
    "long opensearch4sWhole(def left, def right, long least, long most) { " +
      "long a = left == null ? 0L : ((Number) left).longValue(); long b = ((Number) right).longValue(); long sum = a + b; " +
      "if (((a ^ sum) & (b ^ sum)) < 0L || sum < least || sum > most) { throw new ArithmeticException('the sum does not fit the type of the field'); } " +
      "return sum; } "

  private val DecimalFunction =
    "def opensearch4sDecimal(def left, def right) { " +
      "return left == null ? new BigDecimal(right.toString()) : new BigDecimal(left.toString()).add(new BigDecimal(right.toString())); } "

  def write(out: JsonWriter, changes: Vector[Change]): Unit =
    mergeable(changes) match
      case Some(values) => writeDocument(out, "doc", values)
      case None         => writeScript(out, changes)

  def writeScript(out: JsonWriter, changes: Vector[Change]): Unit =
    require(changes.nonEmpty, "this Update changes nothing")
    out.writeKey("script")
    scriptOf(changes).write(out)

  def scriptOf(changes: Vector[Change]): Script =
    val source = StringBuilder()
    var script = Vector.empty[(String, Encoded)]

    def param(value: Encoded): String =
      val name = s"v${script.size}"
      script = script :+ (name, value)
      s"params.$name"

    def ownParam(path: List[String], value: Encoded, position: Int): String =
      if changes.drop(position + 1).exists(_.changesInside(path)) && !value.isScalar
      then s"opensearch4sCopy(${param(value)})"
      else param(value)

    changes.zipWithIndex.foreach {
      case (Change.Run(own), _)                   =>
        source.append(terminated(own.source)): Unit
        script = script ++ own.named
      case (Change.Set(path, value), position)    => source.append(s"${created(path)}${at(path)} = ${ownParam(path, value, position)}; "): Unit
      case (Change.Unset(path), _)                => source.append(s"${guarded(path)}${at(path.init)}.remove(${quoted(path.last)}); "): Unit
      case (Change.Increment(path, by, sum), _)   => source.append(s"${created(path)}${at(path)} = ${summed(at(path), param(by), sum)}; "): Unit
      case (Change.Append(path, value), position) =>
        val target = at(path)
        source.append(
          s"${created(path)}if ($target == null) { $target = new ArrayList(); } else if (!($target instanceof List)) { $target = [$target]; } " +
            s"$target.add(${ownParam(path, value, position)}); "
        ): Unit
      case (Change.Remove(path, value), _)        =>
        val (target, gone) = (at(path), param(value))
        source.append(
          s"${guarded(path)}if ($target instanceof List) { def gone = $gone; $target.removeIf(item -> item == gone); } else if ($target == $gone) { $target = new ArrayList(); } "
        ): Unit
    }

    val functions = List("opensearch4sCopy(" -> CopyFunction, "opensearch4sWhole(" -> WholeFunction, "opensearch4sDecimal(" -> DecimalFunction).collect {
      case (call, function) if source.indexOf(call) >= 0 => function
    }.mkString

    val names = script.map(_._1)
    require(names.distinct.size == names.size, s"a script parameter is named like one of those an Update makes: ${names.mkString(", ")}")

    script.foldLeft(Script(functions + source.toString.trim)) { case (done, (name, value)) => done.add(name, value) }
  end scriptOf

  private def summed(target: String, by: String, sum: Sum): String =
    sum match
      case Sum.Whole(box) => s"opensearch4sWhole($target, $by, $box.MIN_VALUE, $box.MAX_VALUE)"
      case Sum.Binary     => s"($target == null ? 0.0 : ((Number) $target).doubleValue()) + ((Number) $by).doubleValue()"
      case Sum.Decimal    => s"opensearch4sDecimal($target, $by)"

  private def mergeable(changes: Vector[Change]): Option[Vector[(List[String], Encoded)]] =
    val values = changes.collect { case Change.Set(path, value) if !value.isObject => (path, value) }
    Option.when(values.size == changes.size && values.map(_._1).distinct.size == values.size)(values)

  private def writeDocument(out: JsonWriter, key: String, values: Vector[(List[String], Encoded)]): Unit =
    out.obj(key) {
      values.map(_._1.head).distinct.foreach { name =>
        values.filter(_._1.head == name) match
          case Vector((List(_), value)) => out.field(name, value)
          case inner                    => writeDocument(out, name, inner.map((path, value) => (path.tail, value)))
      }
    }

  private def terminated(source: String): String =
    val trimmed = source.trim
    if trimmed.endsWith(";") || trimmed.endsWith("}") then s"$trimmed " else s"$trimmed; "

  private def at(path: List[String]): String = path.map(name => s"[${quoted(name)}]").mkString("ctx._source", "", "")

  private def quoted(name: String): String = s"'${name.replace("\\", "\\\\").replace("'", "\\'")}'"

  private def parents(path: List[String]): List[List[String]] = path.inits.toList.reverse.drop(1).dropRight(1)

  private def created(path: List[String]): String =
    parents(path).map(parent => s"if (${at(parent)} == null) { ${at(parent)} = new HashMap(); } ").mkString

  private def guarded(path: List[String]): String =
    parents(path) match
      case Nil      => ""
      case ancestry => s"if (${ancestry.map(parent => s"${at(parent)} != null").mkString(" && ")}) "
