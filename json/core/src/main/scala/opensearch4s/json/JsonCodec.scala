package opensearch4s.json

import com.github.plokhotnyuk.jsoniter_scala.core.{JsonReader, JsonValueCodec, JsonWriter}

@annotation.implicitNotFound(
  "No JsonCodec[${A}]. Give the type `derives JsonCodec` if it is your own case class, enum or sealed trait; " +
    "an opaque type, or a type from elsewhere, needs a given written by hand — often JsonCodec[Underlying].imap(wrap)(unwrap)"
)
trait JsonCodec[A]:
  def encode(out: JsonWriter, value: A): Unit
  def decode(in: JsonReader): A

  def isAbsent(value: A): Boolean = false
  def onMissing: Option[A]        = None

  def fieldName(name: String): String = name
  def fieldNames: List[String]        = Nil

  def imap[B](f: A => B)(g: B => A): JsonCodec[B] =
    this match
      case fields: FieldsCodec[A @unchecked] => FieldsCodec.mapped(fields, f, g)
      case _                                 => JsonCodec.mapped(this, f, g)

  def iemap[B](f: A => Either[String, B])(g: B => A): JsonCodec[B] = imap(value => f(value).fold(reason => throw JsonError(reason), identity))(g)

object JsonCodec extends JsonCodecDerivation, JsonCollectionInstances:
  inline def apply[A](using instance: JsonCodec[A]): JsonCodec[A] = instance

  def instance[A](write: (JsonWriter, A) => Unit, read: JsonReader => A): JsonCodec[A] =
    new JsonCodec[A]:
      def encode(out: JsonWriter, value: A): Unit = write(out, value)
      def decode(in: JsonReader): A               = read(in)

  def fromJsoniter[A](codec: JsonValueCodec[A], naming: FieldNaming = FieldNaming.identity): JsonCodec[A] =
    new JsonCodec[A]:
      def encode(out: JsonWriter, value: A): Unit  = codec.encodeValue(value, out)
      def decode(in: JsonReader): A                = codec.decodeValue(in, codec.nullValue)
      override def fieldName(name: String): String = naming(name)

  private def mapped[A, B](source: JsonCodec[A], f: A => B, g: B => A): JsonCodec[B] =
    new JsonCodec[B]:
      def encode(out: JsonWriter, value: B): Unit  = source.encode(out, g(value))
      def decode(in: JsonReader): B                = f(source.decode(in))
      override def isAbsent(value: B): Boolean     = source.isAbsent(g(value))
      override def onMissing: Option[B]            = source.onMissing.map(f)
      override def fieldName(name: String): String = source.fieldName(name)
      override def fieldNames: List[String]        = source.fieldNames
