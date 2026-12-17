package opensearch4s.internal

import com.github.plokhotnyuk.jsoniter_scala.core.JsonWriter

private[opensearch4s] object JsonOut:

  extension (out: JsonWriter)
    inline def obj(inline body: Unit): Unit =
      out.writeObjectStart()
      body
      out.writeObjectEnd()

    inline def obj(inline key: String)(inline body: Unit): Unit =
      out.writeKey(key)
      out.writeObjectStart()
      body
      out.writeObjectEnd()

    inline def arr(inline key: String)(inline body: Unit): Unit =
      out.writeKey(key)
      out.writeArrayStart()
      body
      out.writeArrayEnd()

    def field(key: String, value: String): Unit =
      out.writeKey(key)
      out.writeVal(value)

    def field(key: String, value: Boolean): Unit =
      out.writeKey(key)
      out.writeVal(value)

    def field(key: String, value: Int): Unit =
      out.writeKey(key)
      out.writeVal(value)

    def field(key: String, value: Long): Unit =
      out.writeKey(key)
      out.writeVal(value)

    def field(key: String, value: Double): Unit =
      out.writeKey(key)
      out.writeVal(value)

    def field(key: String, value: Float): Unit =
      out.writeKey(key)
      out.writeVal(value)

    def field(key: String, value: Encoded): Unit =
      out.writeKey(key)
      value.write(out)

    def strings(key: String, values: Iterable[String]): Unit =
      out.writeKey(key)
      out.writeArrayStart()
      values.foreach(out.writeVal(_))
      out.writeArrayEnd()
