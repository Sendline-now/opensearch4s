package opensearch4s.internal

import opensearch4s.fields.MappingNode
import opensearch4s.results.MappingDifference
import opensearch4s.json.{JsonCodec, RawJson}

private[opensearch4s] object MappingComparison:
  private type Served = Map[String, RawJson]

  private given served: JsonCodec[Served] = JsonCodec[Map[String, RawJson]]

  private val ObjectType = "object"
  private val DateFormat = "strict_date_optional_time||epoch_millis"
  private val Changeable = Set("search_analyzer", "ignore_above", "ignore_malformed", "coerce", "fielddata")
  private val Essential  = Set("normalizer", "scaling_factor", "dimension")

  def of(declared: MappingNode.Registry, answer: RawJson): List[MappingDifference] =
    answer.as[Served].toList.sortBy(_._1).flatMap { (index, body) =>
      val mappings = inner(body.as[Served], "mappings")
      compare(index, declared, inner(mappings, "properties"), "", "properties")
    }

  private def compare(index: String, declared: MappingNode.Registry, served: Served, prefix: String, key: String): List[MappingDifference] =
    declared.entries.flatMap { (path, node) =>
      val full = prefix + path

      find(served, path.split('.').toList, key) match
        case None        => List(MappingDifference(index, full, typeOf(node), None, isPermanent = false))
        case Some(found) =>
          val (wanted, actual) = (typeOf(node), found.get("type").fold(ObjectType)(plain))

          if wanted != actual
          then List(MappingDifference(index, full, wanted, Some(actual), isPermanent = true))
          else
            compareParams(index, full, wanted, node, found)
              ++ node.children.toList.flatMap(compare(index, _, inner(found, "properties"), s"$full.", "properties"))
              ++ compare(index, node.variants, inner(found, "fields"), s"$full.", "fields")
      end match
    }

  private def compareParams(index: String, path: String, tpe: String, node: MappingNode, served: Served): List[MappingDifference] =
    node.params.toList.filter((name, value) => name != "type" && isPlain(value)).flatMap { (name, value) =>
      val declared  = plain(value)
      val actual    = served.get(name).map(plain).orElse(unwritten(name, tpe, served))
      val isKept    = actual.exists(isSame(declared, _)) || actual.isEmpty && !Essential(name)
      val isLowered = name == "norms" && declared == "false"

      Option.when(!isKept)(MappingDifference(index, s"$path.$name", declared, actual, isPermanent = !Changeable(name) && !isLowered))
    }

  private def unwritten(name: String, tpe: String, served: Served): Option[String] =
    name match
      case "index" | "doc_values"                           => Some("true")
      case "norms"                                          => Some((tpe == "text").toString)
      case "analyzer"                                       => Some("default")
      case "search_analyzer"                                => served.get("analyzer").map(plain).orElse(Some("default"))
      case "format" if tpe == "date" || tpe == "date_nanos" => Some(DateFormat)
      case _                                                => None

  private def find(served: Served, path: List[String], key: String): Option[Served] =
    path match
      case name :: Nil  => served.get(name).map(_.as[Served])
      case name :: rest => served.get(name).flatMap(node => find(inner(node.as[Served], key), rest, key))
      case Nil          => None

  private def inner(node: Served, key: String): Served = node.get(key).fold(Map.empty)(_.as[Served])

  private def typeOf(node: MappingNode): String = node.params.collectFirst { case ("type", value) => plain(value) }.getOrElse(ObjectType)

  private def isPlain(value: RawJson): Boolean = RawJson.startOf(value.text) != '{' && RawJson.startOf(value.text) != '['

  private def plain(value: RawJson): String = if RawJson.startOf(value.text) == '"' then value.as[String] else value.text.trim

  private def isSame(declared: String, served: String): Boolean =
    declared == served || declared.toDoubleOption.exists(number => served.toDoubleOption.contains(number))
