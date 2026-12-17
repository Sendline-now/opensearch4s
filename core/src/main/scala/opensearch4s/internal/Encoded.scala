package opensearch4s.internal

import scala.compiletime.asMatchable

import com.github.plokhotnyuk.jsoniter_scala.core.JsonWriter

import opensearch4s.json.{JsonBytes, JsonCodec, RawJson}

private[opensearch4s] final class Encoded private (val value: Any, codec: JsonCodec[Any]):
  def write(out: JsonWriter): Unit = codec.encode(out, value)

  def json: String = JsonBytes.writeString(value)(using codec)

  def isObject: Boolean = RawJson.startOf(json) == '{'
  def isScalar: Boolean = RawJson.startOf(json) != '{' && RawJson.startOf(json) != '['

  override def equals(other: Any): Boolean =
    other.asMatchable match
      case that: Encoded => value == that.value
      case _             => false

  override def hashCode: Int    = value.hashCode
  override def toString: String = json

private[opensearch4s] object Encoded:
  def apply[A](value: A)(using codec: JsonCodec[A]): Encoded = new Encoded(value, codec.asInstanceOf[JsonCodec[Any]])
