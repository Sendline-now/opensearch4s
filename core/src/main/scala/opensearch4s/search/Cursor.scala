package opensearch4s.search

import java.util.Base64
import java.nio.charset.StandardCharsets.UTF_8

import scala.util.control.NonFatal
import scala.compiletime.asMatchable

import opensearch4s.json.RawJson

final class Cursor private (private[opensearch4s] val values: RawJson, private[opensearch4s] val sort: Int):
  def token: String = Base64.getUrlEncoder.withoutPadding.encodeToString(s"$sort${values.text}".getBytes(UTF_8))

  override def equals(other: Any): Boolean =
    other.asMatchable match
      case that: Cursor => values == that.values && sort == that.sort
      case _            => false

  override def hashCode: Int    = (values, sort).hashCode
  override def toString: String = s"Cursor($token)"

object Cursor:
  private val NotACursor = Left("not a search cursor")

  private[opensearch4s] def apply(values: RawJson, sort: Int): Cursor = new Cursor(values, sort)

  def parse(token: String): Either[String, Cursor] =
    try
      val (sort, values) = new String(Base64.getUrlDecoder.decode(token), UTF_8).span(_ != '[')
      sort.toIntOption.filter(_ => values.nonEmpty).fold(NotACursor)(key => Right(Cursor(RawJson(values), key)))
    catch case NonFatal(_) => NotACursor
