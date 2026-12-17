package opensearch4s.json

import java.io.OutputStream

import scala.util.control.NonFatal

import com.github.plokhotnyuk.jsoniter_scala.core.{JsonCodec as _, *}

object JsonBytes:
  private val LongestText                  = Int.MaxValue - 2
  private val ReaderSettings: ReaderConfig = ReaderConfig.withAppendHexDumpToParseException(false).withMaxCharBufSize(LongestText)

  def read[A](bytes: Array[Byte])(using codec: JsonCodec[A]): A = readWith(bytes)(codec.decode)

  def write[A](value: A)(using codec: JsonCodec[A]): Array[Byte] = writeWith(codec.encode(_, value))

  def readString[A](text: String)(using JsonCodec[A]): A = read(text.getBytes("UTF-8"))

  def writeString[A](value: A)(using JsonCodec[A]): String = new String(write(value), "UTF-8")

  def readWith[A](bytes: Array[Byte])(decode: JsonReader => A): A =
    val codec = new JsonValueCodec[A]:
      def nullValue: A                                 = null.asInstanceOf[A]
      def decodeValue(in: JsonReader, default: A): A   = decode(in)
      def encodeValue(value: A, out: JsonWriter): Unit = out.encodeError("this codec only reads")

    try
      reading.once(
        free = readFromArray(bytes, ReaderSettings)(using codec),
        busy = readFromArrayReentrant(bytes, ReaderSettings)(using codec),
      )
    catch case NonFatal(error) => throw JsonError.from(error)
  end readWith

  def writeWith(encode: JsonWriter => Unit): Array[Byte] =
    encoding {
      writing.once(
        free = writeToArray(encode)(using Writing),
        busy = writeToArrayReentrant(encode)(using Writing),
      )
    }

  private[opensearch4s] def writeTo(out: OutputStream)(encode: JsonWriter => Unit): Unit =
    encoding {
      writing.once(
        free = writeToStream(encode, out)(using Writing),
        busy = writeToStreamReentrant(encode, out)(using Writing),
      )
    }

  private inline def encoding[A](inline write: A): A =
    try write
    catch case error: JsonWriterException => throw IllegalArgumentException(s"a value has no JSON form: ${error.getMessage}", error)

  private val reading = Turn()
  private val writing = Turn()

  private final class Turn:
    private val taken = ThreadLocal.withInitial[Array[Boolean]](() => Array(false))

    def once[A](free: => A, busy: => A): A =
      val held = taken.get

      if held(0)
      then busy
      else
        held(0) = true
        try free
        finally held(0) = false
    end once
  end Turn

  private object Writing extends JsonValueCodec[JsonWriter => Unit]:
    def nullValue: JsonWriter => Unit                                                = _ => ()
    def decodeValue(in: JsonReader, default: JsonWriter => Unit): JsonWriter => Unit = in.decodeError("this codec only writes")
    def encodeValue(encode: JsonWriter => Unit, out: JsonWriter): Unit               = encode(out)
