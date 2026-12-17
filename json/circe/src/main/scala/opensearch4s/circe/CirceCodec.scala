package opensearch4s.circe

import java.nio.ByteBuffer

import io.circe.jawn.parseByteBuffer
import io.circe.{Decoder, DecodingFailure, Encoder, Printer}
import com.github.plokhotnyuk.jsoniter_scala.core.{JsonReader, JsonWriter}

import opensearch4s.json.{FieldNaming, JsonCodec, JsonError}

object CirceCodec:

  def apply[A](naming: FieldNaming = FieldNaming.identity)(using encoder: Encoder[A], decoder: Decoder[A]): JsonCodec[A] =
    new JsonCodec[A]:
      def encode(out: JsonWriter, value: A): Unit  = out.writeRawVal(Printer.noSpaces.print(encoder(value)).getBytes("UTF-8"))
      def decode(in: JsonReader): A                = read(in.readRawValAsBytes())
      override def fieldName(name: String): String = naming(name)

  private def read[A](bytes: Array[Byte])(using decoder: Decoder[A]): A =
    parseByteBuffer(ByteBuffer.wrap(bytes)).flatMap(decoder.decodeJson) match
      case Right(value)                  => value
      case Left(failed: DecodingFailure) => throw new JsonError(pathOf(failed), failed.message)
      case Left(error)                   => throw JsonError(error.getMessage)

  private def pathOf(failed: DecodingFailure): List[String] =
    failed.pathToRootString.toList.flatMap(_.split("[.\\[\\]]").filter(_.nonEmpty))
