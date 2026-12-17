package opensearch4s

import com.github.plokhotnyuk.jsoniter_scala.core.JsonWriter

import opensearch4s.http.HttpRequest
import opensearch4s.internal.JsonOut.*
import opensearch4s.json.{JsonCodec, KeyCodec, RawJson}

sealed abstract class IndexDefinition[A, Id](val indexName: String)(using documents: JsonCodec[A], private[opensearch4s] val idCodec: KeyCodec[Id])
    extends Fields[A](using documents):
  IndexDefinition.checkedName(indexName): Unit

  private[opensearch4s] def idOf(document: A): Option[Id]

  private[opensearch4s] final def idText(id: Id): String =
    val text = idCodec.encodeKey(id)
    require(!HttpRequest.isUnaddressable(text), s"'$text' cannot be the id of a document of $indexName")
    text

  def indexSettings: IndexSettings = IndexSettings.Default

  def unmappedFields: UnmappedFields = UnmappedFields.Mapped

  final def indexMapping: RawJson = rendered(out => out.obj(writeMapping(out)))

  final def indexBody: RawJson =
    rendered { out =>
      out.obj {
        indexSettings.write(out, mappingNodes.usesVectors)
        out.obj("mappings")(writeMapping(out))
      }
    }

  private def writeMapping(out: JsonWriter): Unit =
    if unmappedFields != UnmappedFields.Mapped then out.field("dynamic", unmappedFields.rendered)
    mappingNodes.write(out, "properties")

  private def rendered(write: JsonWriter => Unit): RawJson = RawJson.written(write)

private[opensearch4s] object IndexDefinition:

  def checkedName(name: String): String =
    require(!HttpRequest.isUnaddressable(name), s"'$name' cannot be the name of an index")
    name

abstract class Index[A, Id](name: String, id: A => Id)(using JsonCodec[A], KeyCodec[Id]) extends IndexDefinition[A, Id](name):
  private[opensearch4s] final def idOf(document: A): Option[Id] = Some(id(document))

abstract class KeylessIndex[A](name: String)(using JsonCodec[A]) extends IndexDefinition[A, String](name):
  private[opensearch4s] final def idOf(document: A): Option[String] = None

enum UnmappedFields(private[opensearch4s] val rendered: String):
  case Mapped   extends UnmappedFields("true")
  case Ignored  extends UnmappedFields("false")
  case Rejected extends UnmappedFields("strict")
