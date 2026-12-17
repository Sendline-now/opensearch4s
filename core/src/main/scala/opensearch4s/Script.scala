package opensearch4s

import scala.compiletime.asMatchable

import com.github.plokhotnyuk.jsoniter_scala.core.JsonWriter

import opensearch4s.json.JsonCodec
import opensearch4s.internal.Encoded
import opensearch4s.internal.JsonOut.*

final class Script private (val source: String, private val params: Vector[(String, Encoded)]):
  def param[A](name: String, value: A)(using JsonCodec[A]): Script = new Script(source, params :+ (name, Encoded(value)))

  private[opensearch4s] def add(name: String, value: Encoded): Script = new Script(source, params :+ (name, value))

  private[opensearch4s] def named: Vector[(String, Encoded)] = params

  private[opensearch4s] def write(out: JsonWriter): Unit =
    out.obj {
      out.field("lang", "painless")
      out.field("source", source)
      if params.nonEmpty
      then
        out.obj("params") {
          params.foreach((name, value) => out.field(name, value))
        }
    }

  override def equals(other: Any): Boolean =
    other.asMatchable match
      case that: Script => source == that.source && params == that.params
      case _            => false

  override def hashCode: Int    = (source, params).hashCode
  override def toString: String = s"Script($source, ${params.mkString(", ")})"

object Script:
  def apply(source: String): Script = new Script(source, Vector.empty)
