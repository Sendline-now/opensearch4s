package opensearch4s.json

import scala.deriving.Mirror
import scala.util.control.NonFatal
import scala.annotation.publicInBinary
import scala.compiletime.constValueTuple

import com.github.plokhotnyuk.jsoniter_scala.core.{JsonReader, JsonWriter}

object ProductDerivation:

  private val Unread: AnyRef = new Object

  private final class Values(values: Array[Any]) extends Product:
    def productArity: Int            = values.length
    def productElement(n: Int): Any  = values(n)
    def canEqual(that: Any): Boolean = false

  inline def derived[A](using m: Mirror.ProductOf[A], config: JsonCodecConfig): JsonCodec[A] =
    build[A](
      mirror = m,
      names = constValueTuple[m.MirroredElemLabels].toArray.map(_.asInstanceOf[String]),
      storedNames = ProductMacro.storedNames[A],
      notStored = ProductMacro.notStored[A],
      config = config,
      defaults = ProductMacro.defaults[A],
      codecsThunk = ProductMacro.codecs[A],
    )

  @publicInBinary private[opensearch4s] def build[A](
      mirror: Mirror.ProductOf[A],
      names: Array[String],
      storedNames: Array[String],
      notStored: Array[Boolean],
      config: JsonCodecConfig,
      defaults: Map[Int, () => Any],
      codecsThunk: () => Array[JsonCodec[Any]],
  ): JsonCodec[A] =
    val labels  = Array.tabulate(names.length)(i => if storedNames.isDefinedAt(i) && storedNames(i) != null then storedNames(i) else config.fieldNaming(names(i)))
    val skipped = Array.tabulate(names.length)(i => notStored.isDefinedAt(i) && notStored(i))
    val written = labels.indices.filterNot(skipped).map(labels).toList

    require(
      written.distinct.length == written.length,
      s"JsonCodecConfig.fieldNaming and @stored produced duplicate field names: ${written.mkString(", ")}",
    )

    ProductCodec[A](
      mirror = mirror,
      names = names,
      labels = labels,
      skipped = skipped,
      naming = config.fieldNaming,
      omitAbsent = config.omitNoneFields,
      defaults = if config.decodeMissingAsDefault then defaults else defaults.filter((index, _) => skipped(index)),
      codecsThunk = codecsThunk,
    )
  end build

  private final class ProductCodec[A](
      mirror: Mirror.ProductOf[A],
      names: Array[String],
      labels: Array[String],
      skipped: Array[Boolean],
      naming: FieldNaming,
      omitAbsent: Boolean,
      defaults: Map[Int, () => Any],
      codecsThunk: () => Array[JsonCodec[Any]],
  ) extends FieldsCodec[A]:
    private lazy val codecs  = codecsThunk()
    private lazy val omitted = Array.tabulate(labels.length)(i => omitAbsent && defaults.get(i).forall(default => codecs(i).isAbsent(default())))
    private val plainKeys    = labels.map(_.forall(JsonWriter.isNonEscapedAscii))

    override val fieldNames: List[String] = labels.indices.filterNot(skipped).map(labels).toList

    override def fieldName(name: String): String =
      val index = names.indexOf(name)
      if index < 0 then naming(name) else labels(index)

    def isEmpty: Boolean = labels.isEmpty

    def empty: A =
      if isEmpty
      then mirror.fromProduct(EmptyTuple)
      else throw UnsupportedOperationException("a case with fields has no empty value")

    def writeFields(out: JsonWriter, value: A): Unit =
      val product     = value.asInstanceOf[Product]
      val fieldCodecs = codecs
      var i           = 0

      while i < labels.length
      do
        val field = product.productElement(i)

        if !skipped(i) && !(fieldCodecs(i).isAbsent(field) && omitted(i))
        then
          if plainKeys(i) then out.writeNonEscapedAsciiKey(labels(i)) else out.writeKey(labels(i))
          fieldCodecs(i).encode(out, field)

        i += 1
      end while
    end writeFields

    def readFields(in: JsonReader): A =
      val fieldCodecs = codecs
      val values      = new Array[Any](labels.length)
      java.util.Arrays.fill(values.asInstanceOf[Array[AnyRef]], Unread)

      if !in.isNextToken('}')
      then
        in.rollbackToken()
        var expected = 0

        while
          val index = indexOf(in, in.readKeyAsCharBuf(), expected)

          if index < 0
          then in.skip()
          else
            try values(index) = fieldCodecs(index).decode(in)
            catch case NonFatal(error) => throw JsonError.at(labels(index), error)
            expected = index + 1

          in.isNextToken(',')
        do ()

        if !in.isCurrentToken('}') then in.objectEndOrCommaError()
      end if

      complete(values, fieldCodecs)
      mirror.fromProduct(Values(values))
    end readFields

    private def indexOf(in: JsonReader, length: Int, expected: Int): Int =
      var i     = expected
      var found = -1

      while found < 0 && i < labels.length
      do
        if !skipped(i) && in.isCharBufEqualsTo(length, labels(i)) then found = i
        i += 1
      end while

      i = 0
      while found < 0 && i < expected
      do
        if !skipped(i) && in.isCharBufEqualsTo(length, labels(i)) then found = i
        i += 1
      end while

      found
    end indexOf

    private def complete(values: Array[Any], fieldCodecs: Array[JsonCodec[Any]]): Unit =
      var i = 0

      while i < values.length
      do
        if values(i).asInstanceOf[AnyRef] eq Unread
        then
          values(i) = defaults.get(i) match
            case Some(default) => default()
            case None          => fieldCodecs(i).onMissing.getOrElse(throw JsonError.missing(labels(i)))
        i += 1
      end while
    end complete
  end ProductCodec
