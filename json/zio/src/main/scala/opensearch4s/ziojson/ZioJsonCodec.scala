package opensearch4s.ziojson

import java.nio.charset.StandardCharsets.UTF_8

import zio.json.{JsonDecoder, JsonEncoder}
import com.github.plokhotnyuk.jsoniter_scala.core.{JsonReader, JsonWriter}

import opensearch4s.json.{FieldNaming, JsonCodec, JsonError}

object ZioJsonCodec:

  def apply[A](naming: FieldNaming = FieldNaming.identity)(using encoder: JsonEncoder[A], decoder: JsonDecoder[A]): JsonCodec[A] =
    new JsonCodec[A]:
      def encode(out: JsonWriter, value: A): Unit  = out.writeRawVal(encoder.encodeJson(value, None).toString.getBytes(UTF_8))
      def decode(in: JsonReader): A                = read(in.readRawValAsBytes())
      override def fieldName(name: String): String = naming(name)

  private def read[A](bytes: Array[Byte])(using decoder: JsonDecoder[A]): A =
    decoder.decodeJson(new String(bytes, UTF_8)).fold(message => throw errorOf(message), identity)

  private def errorOf(message: String): JsonError =
    val reason = message.indexOf('(')

    if reason < 0
    then JsonError(message)
    else new JsonError(message.take(reason).split("[.\\[\\]]").filter(_.nonEmpty).toList, message.drop(reason + 1).stripSuffix(")"))
  end errorOf
