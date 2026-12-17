package opensearch4s.json

import java.nio.charset.StandardCharsets.UTF_8

import scala.compiletime.asMatchable

import com.github.plokhotnyuk.jsoniter_scala.core.JsonWriter

final class RawJson private (private val bytes: Array[Byte]):
  def text: String = new String(bytes, UTF_8)

  def as[A](using JsonCodec[A]): A = JsonBytes.read[A](bytes)

  override def equals(other: Any): Boolean =
    other.asMatchable match
      case that: RawJson => java.util.Arrays.equals(bytes, that.bytes)
      case _             => false

  override def hashCode: Int = java.util.Arrays.hashCode(bytes)

  override def toString: String = text

object RawJson:
  def apply(text: String): RawJson =
    val bytes = text.getBytes(UTF_8)

    require(JsonText.isOneValue(bytes), "RawJson takes one JSON value, and this text is not one")
    new RawJson(bytes)
  end apply

  def of[A](value: A)(using JsonCodec[A]): RawJson = new RawJson(JsonBytes.write(value))

  private[opensearch4s] def startOf(text: String): Char = text.find(_ > ' ').getOrElse(' ')

  private[opensearch4s] def written(write: JsonWriter => Unit): RawJson = new RawJson(JsonBytes.writeWith(write))

  given codec: JsonCodec[RawJson] =
    JsonCodec.instance(
      (out, value) => out.writeRawVal(value.bytes),
      in => new RawJson(in.readRawValAsBytes()),
    )
