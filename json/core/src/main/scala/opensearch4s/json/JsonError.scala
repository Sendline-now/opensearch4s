package opensearch4s.json

import scala.util.control.NonFatal

final class JsonError(val path: List[String], val reason: String, cause: Throwable = null) extends RuntimeException(JsonError.render(path, reason), cause, true, false)

object JsonError:
  def apply(reason: String): JsonError = new JsonError(Nil, reason)

  def missing(field: String): JsonError = new JsonError(List(field), "the field is missing")

  def from(error: Throwable): JsonError =
    error match
      case already: JsonError => already
      case other              => new JsonError(Nil, Option(other.getMessage).getOrElse(other.getClass.getName), other)

  def at(segment: String, error: Throwable): JsonError =
    val inner = from(error)
    new JsonError(segment :: inner.path, inner.reason, inner.getCause)

  private[opensearch4s] inline def under[A](inline segment: String)(inline decode: A): A =
    try decode
    catch case NonFatal(error) => throw at(segment, error)

  private def render(path: List[String], reason: String): String =
    if path.isEmpty
    then reason
    else path.mkString("", ".", s": $reason")
