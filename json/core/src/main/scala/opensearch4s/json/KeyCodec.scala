package opensearch4s.json

import java.util.UUID

import scala.util.control.NonFatal

@annotation.implicitNotFound(
  "No KeyCodec[${K}]. It turns a map key or a document id into text: String, Int, Long and UUID have one, " +
    "a wrapper over them takes KeyCodec[Underlying].imap(wrap)(unwrap)"
)
trait KeyCodec[K]:
  def encodeKey(key: K): String
  def decodeKey(raw: String): Either[String, K]

  def imap[L](f: K => L)(g: L => K): KeyCodec[L] = KeyCodec.instance(key => encodeKey(g(key)), decodeKey(_).map(f))

object KeyCodec:
  inline def apply[K](using instance: KeyCodec[K]): KeyCodec[K] = instance

  def instance[K](encode: K => String, decode: String => Either[String, K]): KeyCodec[K] =
    new KeyCodec[K]:
      def encodeKey(key: K): String                 = encode(key)
      def decodeKey(raw: String): Either[String, K] = decode(raw)

  given string: KeyCodec[String] = instance(identity, Right(_))
  given int: KeyCodec[Int]       = instance(_.toString, raw => raw.toIntOption.toRight("the key is not an Int"))
  given long: KeyCodec[Long]     = instance(_.toString, raw => raw.toLongOption.toRight("the key is not a Long"))

  given uuid: KeyCodec[UUID] = instance(
    _.toString,
    raw =>
      try Right(UUID.fromString(raw))
      catch case NonFatal(_) => Left("the key is not a UUID"),
  )
