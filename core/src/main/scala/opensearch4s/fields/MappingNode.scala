package opensearch4s.fields

import scala.collection.mutable.LinkedHashMap

import com.github.plokhotnyuk.jsoniter_scala.core.JsonWriter

import opensearch4s.json.RawJson
import opensearch4s.internal.JsonOut.*

private[opensearch4s] final class MappingNode(
    val params: Vector[(String, RawJson)],
    val children: Option[MappingNode.Registry] = None,
):
  val variants: MappingNode.Registry = MappingNode.Registry()

  def usesVectors: Boolean = params.contains(MappingNode.VectorType) || children.exists(_.usesVectors)

  def write(out: JsonWriter): Unit =
    params.foreach((name, value) => out.field(name, internalValue(value)))
    children.foreach(_.write(out, "properties"))
    if variants.nonEmpty then variants.write(out, "fields")

  private def internalValue(value: RawJson) = opensearch4s.internal.Encoded(value)

private[opensearch4s] object MappingNode:
  private val VectorType: (String, RawJson) = ("type", RawJson.of("knn_vector"))

  def of(tpe: String, params: Vector[(String, RawJson)]): MappingNode =
    MappingNode(if params.exists(_._1 == "type") then params else ("type", RawJson.of(tpe)) +: params)

  final class Registry:
    private val nodes  = LinkedHashMap.empty[String, MappingNode]
    private var closed = false

    def nonEmpty: Boolean    = nodes.nonEmpty
    def usesVectors: Boolean = nodes.values.exists(_.usesVectors)
    def names: Set[String]   = nodes.keysIterator.map(_.takeWhile(_ != '.')).toSet

    def entries: List[(String, MappingNode)] = synchronized(nodes.toList)

    def apply(path: String): MappingNode =
      nodes.getOrElse(path, throw IllegalArgumentException(s"'$path' is not declared in this index"))

    def add(path: String, node: MappingNode): Unit =
      synchronized {
        if closed then throw IllegalStateException(s"'$path' is declared after the mapping was already read; declare every field as a val of the object")
        if nodes.contains(path) then throw IllegalArgumentException(s"'$path' is declared twice; an extra way to index it is added with field.variant")
        nodes.update(path, node)
      }

    def write(out: JsonWriter, key: String): Unit =
      synchronized { closed = true }
      out.obj(key) {
        nodes.foreach { (path, node) =>
          out.obj(path)(node.write(out))
        }
      }
  end Registry
