package opensearch4s.json

import scala.deriving.Mirror
import scala.annotation.publicInBinary
import scala.compiletime.constValueTuple
import scala.quoted.{Expr, Quotes, Type, Varargs}

import com.github.plokhotnyuk.jsoniter_scala.core.{JsonReader, JsonWriter}

object SumDerivation:

  private val ValueField = "value"

  inline def derived[A](using mirror: Mirror.SumOf[A], config: JsonCodecConfig): JsonCodec[A] =
    make[A](
      mirror = mirror,
      names = constValueTuple[mirror.MirroredElemLabels].toArray.map(_.asInstanceOf[String]),
      config = config,
      codecsThunk = childCodecs[A](mirror, config),
    )

  private inline def childCodecs[A](mirror: Mirror.SumOf[A], config: JsonCodecConfig): () => Array[JsonCodec[Any]] =
    ${ childCodecsOf[A]('mirror, 'config) }

  @publicInBinary private[json] def childCodecsOf[A: Type](mirror: Expr[Mirror.SumOf[A]], config: Expr[JsonCodecConfig])(using
      quotes: Quotes
  ): Expr[() => Array[JsonCodec[Any]]] =
    import quotes.reflect.*

    def codecOf[T: Type]: Expr[JsonCodec[Any]] =
      Expr.summon[JsonCodec[T]] match
        case Some(codec) => '{ $codec.asInstanceOf[JsonCodec[Any]] }
        case None        =>
          Expr.summon[Mirror.Of[T]] match
            case Some(childMirror) => '{ JsonCodec.derived[T](using $childMirror, $config).asInstanceOf[JsonCodec[Any]] }
            case None              => report.errorAndAbort(s"No JsonCodec[${Type.show[T]}] for a case of ${Type.show[A]}, and no Mirror to derive one from")

    def cases(elements: Type[?]): List[Expr[JsonCodec[Any]]] =
      elements match
        case '[EmptyTuple]   => Nil
        case '[head *: tail] => codecOf[head] :: cases(Type.of[tail])
        case _               => report.errorAndAbort(s"Cannot list the cases of ${Type.show[A]}")

    mirror match
      case '{ $_ : Mirror.SumOf[A] { type MirroredElemTypes = elements } } =>
        val built = cases(Type.of[elements])
        '{ () => Array[JsonCodec[Any]](${ Varargs(built) }*) }
      case _                                                               =>
        report.errorAndAbort(s"Cannot read the cases of ${Type.show[A]} from its Mirror")
  end childCodecsOf

  @publicInBinary private[json] def make[A](
      mirror: Mirror.SumOf[A],
      names: Array[String],
      config: JsonCodecConfig,
      codecsThunk: () => Array[JsonCodec[Any]],
  ): JsonCodec[A] =
    val tags = names.map(config.discriminatorNaming(_))
    require(tags.distinct.length == tags.length, s"JsonCodecConfig.discriminatorNaming produced duplicate discriminators: ${tags.mkString(", ")}")

    SumCodec[A](mirror, tags, config, codecsThunk)

  private final class SumCodec[A](
      mirror: Mirror.SumOf[A],
      tags: Array[String],
      config: JsonCodecConfig,
      codecsThunk: () => Array[JsonCodec[Any]],
  ) extends JsonCodec[A]:
    private val field = config.discriminatorField

    private lazy val codecs: Array[JsonCodec[Any]] =
      val built = codecsThunk()

      built.indices.foreach { i =>
        require(
          !built(i).fieldNames.contains(field),
          s"the case '${tags(i)}' declares a field stored as '$field', which collides with the discriminator of the sum",
        )
      }

      built
    end codecs

    private lazy val plain: Boolean =
      codecs.forall {
        case fields: FieldsCodec[?] => fields.isEmpty
        case _                      => false
      }

    override def fieldName(name: String): String = config.fieldNaming(name)

    def encode(out: JsonWriter, value: A): Unit =
      val ordinal = mirror.ordinal(value)

      if plain
      then out.writeVal(tags(ordinal))
      else
        out.writeObjectStart()
        out.writeKey(field)
        out.writeVal(tags(ordinal))
        codecs(ordinal) match
          case fields: FieldsCodec[Any] => fields.writeFields(out, value)
          case nested                   =>
            out.writeNonEscapedAsciiKey(ValueField)
            nested.encode(out, value)
        out.writeObjectEnd()
    end encode

    def decode(in: JsonReader): A =
      if in.isNextToken('"')
      then
        in.rollbackToken()
        codecs(readTag(in)) match
          case fields: FieldsCodec[Any] if fields.isEmpty => fields.empty.asInstanceOf[A]
          case _                                          => in.decodeError("the case carries fields, so it cannot be read from a bare string")
      else if in.isCurrentToken('{')
      then readObject(in)
      else in.decodeError(if plain then "expected a string" else "expected an object")
    end decode

    private def readObject(in: JsonReader): A =
      in.setMark()
      if in.isNextToken('}') then throw JsonError.missing(field)
      in.rollbackToken()
      if !in.skipToKey(field) then throw JsonError.missing(field)

      val ordinal = JsonError.under(field)(readTag(in))
      in.rollbackToMark()

      codecs(ordinal) match
        case fields: FieldsCodec[Any] => fields.readFields(in).asInstanceOf[A]
        case nested                   => readNested(in, nested).asInstanceOf[A]
    end readObject

    private def readNested(in: JsonReader, codec: JsonCodec[Any]): Any =
      var value: Option[Any] = None

      while
        if in.isCharBufEqualsTo(in.readKeyAsCharBuf(), ValueField)
        then value = Some(JsonError.under(ValueField)(codec.decode(in)))
        else in.skip()
        in.isNextToken(',')
      do ()

      if !in.isCurrentToken('}') then in.objectEndOrCommaError()
      value.getOrElse(throw JsonError.missing(ValueField))
    end readNested

    private def readTag(in: JsonReader): Int =
      val length = in.readStringAsCharBuf()
      var i      = 0
      while i < tags.length && !in.isCharBufEqualsTo(length, tags(i)) do i += 1
      if i == tags.length then in.decodeError(s"expected one of ${tags.mkString(", ")}") else i
  end SumCodec
