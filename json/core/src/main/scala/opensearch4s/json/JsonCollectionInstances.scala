package opensearch4s.json

import scala.collection.mutable.Builder

import com.github.plokhotnyuk.jsoniter_scala.core.{JsonReader, JsonWriter}

private[json] trait JsonCollectionInstances extends JsonPrimitiveInstances:

  given option: [A] => (inner: JsonCodec[A]) => JsonCodec[Option[A]] =
    new JsonCodec[Option[A]]:
      def encode(out: JsonWriter, value: Option[A]): Unit =
        value match
          case Some(a) => inner.encode(out, a)
          case None    => out.writeNull()

      def decode(in: JsonReader): Option[A]            = JsonFields.nullable(in)(inner.decode)
      override def isAbsent(value: Option[A]): Boolean = value.isEmpty
      override def onMissing: Option[Option[A]]        = Some(None)
      override def fieldName(name: String): String     = inner.fieldName(name)
      override def fieldNames: List[String]            = inner.fieldNames

  given list: [A] => (inner: JsonCodec[A]) => JsonCodec[List[A]]     = JsonCollectionInstances.Elements(inner, () => List.newBuilder[A])
  given vector: [A] => (inner: JsonCodec[A]) => JsonCodec[Vector[A]] = JsonCollectionInstances.Elements(inner, () => Vector.newBuilder[A])
  given seq: [A] => (inner: JsonCodec[A]) => JsonCodec[Seq[A]]       = JsonCollectionInstances.Elements(inner, () => Seq.newBuilder[A])
  given set: [A] => (inner: JsonCodec[A]) => JsonCodec[Set[A]]       = JsonCollectionInstances.Elements(inner, () => Set.newBuilder[A])

  given floats: JsonCodec[Array[Float]] = JsonCollectionInstances.Floats

  given map: [K, V] => (keys: KeyCodec[K], inner: JsonCodec[V]) => JsonCodec[Map[K, V]] =
    new JsonCodec[Map[K, V]]:
      def encode(out: JsonWriter, values: Map[K, V]): Unit =
        out.writeObjectStart()
        values.foreachEntry { (key, value) =>
          out.writeKey(keys.encodeKey(key))
          inner.encode(out, value)
        }
        out.writeObjectEnd()
      end encode

      override def onMissing: Option[Map[K, V]] = Some(Map.empty)

      def decode(in: JsonReader): Map[K, V] = JsonFields.nullable(in)(decodeObject).getOrElse(Map.empty)

      private def decodeObject(in: JsonReader): Map[K, V] =
        val builder = Map.newBuilder[K, V]

        JsonFields.foreachKey(in) { raw =>
          val key = keys.decodeKey(raw).fold(reason => throw JsonError.at(raw, JsonError(reason)), identity)
          builder.addOne((key, JsonError.under(raw)(inner.decode(in)))): Unit
        }

        builder.result()
      end decodeObject

private object JsonCollectionInstances:

  final class Elements[A, C <: Iterable[A]](inner: JsonCodec[A], builder: () => Builder[A, C]) extends JsonCodec[C]:
    override def fieldName(name: String): String = inner.fieldName(name)
    override def fieldNames: List[String]        = inner.fieldNames
    override def onMissing: Option[C]            = Some(builder().result())

    def encode(out: JsonWriter, values: C): Unit =
      out.writeArrayStart()
      values.foreach(inner.encode(out, _))
      out.writeArrayEnd()
    end encode

    def decode(in: JsonReader): C =
      val elements = builder()

      if in.isNextToken('[')
      then
        var index = 0
        in.rollbackToken()
        JsonFields.foreachElement(in) {
          elements.addOne(JsonError.under(index.toString)(inner.decode(in))): Unit
          index += 1
        }
      else if in.isCurrentToken('n')
      then in.readNullOrError((), "expected an array, one value or null"): Unit
      else
        in.rollbackToken()
        elements.addOne(inner.decode(in)): Unit

      elements.result()
    end decode
  end Elements

  object Floats extends JsonCodec[Array[Float]]:
    private val InitialSize = 128

    def encode(out: JsonWriter, values: Array[Float]): Unit =
      out.writeArrayStart()
      var i = 0
      while i < values.length
      do
        out.writeVal(values(i))
        i += 1
      out.writeArrayEnd()
    end encode

    def decode(in: JsonReader): Array[Float] =
      var values = new Array[Float](InitialSize)
      var size   = 0

      JsonFields.foreachElement(in) {
        if size == values.length then values = java.util.Arrays.copyOf(values, size * 2)
        values(size) = in.readFloat()
        size += 1
      }

      if size == values.length then values else java.util.Arrays.copyOf(values, size)
    end decode
  end Floats
