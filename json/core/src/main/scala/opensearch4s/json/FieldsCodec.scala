package opensearch4s.json

import com.github.plokhotnyuk.jsoniter_scala.core.{JsonReader, JsonWriter}

private[opensearch4s] trait FieldsCodec[A] extends JsonCodec[A]:
  def writeFields(out: JsonWriter, value: A): Unit
  def readFields(in: JsonReader): A
  def isEmpty: Boolean
  def empty: A

  def encode(out: JsonWriter, value: A): Unit =
    out.writeObjectStart()
    writeFields(out, value)
    out.writeObjectEnd()

  def decode(in: JsonReader): A =
    if in.isNextToken('{')
    then readFields(in)
    else in.decodeError("expected an object")

private[opensearch4s] object FieldsCodec:
  def mapped[A, B](source: FieldsCodec[A], f: A => B, g: B => A): FieldsCodec[B] =
    new FieldsCodec[B]:
      def writeFields(out: JsonWriter, value: B): Unit = source.writeFields(out, g(value))
      def readFields(in: JsonReader): B                = f(source.readFields(in))
      def isEmpty: Boolean                             = source.isEmpty
      def empty: B                                     = f(source.empty)
      override def isAbsent(value: B): Boolean         = source.isAbsent(g(value))
      override def onMissing: Option[B]                = source.onMissing.map(f)
      override def fieldName(name: String): String     = source.fieldName(name)
      override def fieldNames: List[String]            = source.fieldNames
