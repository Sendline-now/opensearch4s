package opensearch4s.fields

import com.github.plokhotnyuk.jsoniter_scala.core.JsonWriter

import opensearch4s.json.RawJson
import opensearch4s.internal.JsonOut.*

enum VectorEngine(private[opensearch4s] val name: String):
  case Lucene extends VectorEngine("lucene")
  case Faiss  extends VectorEngine("faiss")

enum VectorSpace(private[opensearch4s] val name: String):
  case L2               extends VectorSpace("l2")
  case CosineSimilarity extends VectorSpace("cosinesimil")
  case InnerProduct     extends VectorSpace("innerproduct")

final class VectorOptions private (engine: VectorEngine, space: VectorSpace, m: Option[Int], efConstruction: Option[Int]):
  def withEngine(value: VectorEngine): VectorOptions = VectorOptions(value, space, m, efConstruction)
  def withSpace(value: VectorSpace): VectorOptions   = VectorOptions(engine, value, m, efConstruction)
  def withM(connections: Int): VectorOptions         = VectorOptions(engine, space, Some(connections), efConstruction)
  def withEfConstruction(size: Int): VectorOptions   = VectorOptions(engine, space, m, Some(size))

  private[opensearch4s] def method: RawJson = RawJson.written(write)

  private def write(out: JsonWriter): Unit =
    out.obj {
      out.field("name", "hnsw")
      out.field("engine", engine.name)
      out.field("space_type", space.name)
      if m.isDefined || efConstruction.isDefined
      then
        out.obj("parameters") {
          m.foreach(out.field("m", _))
          efConstruction.foreach(out.field("ef_construction", _))
        }
    }

object VectorOptions:
  val Default: VectorOptions = new VectorOptions(VectorEngine.Lucene, VectorSpace.L2, None, None)

  private def apply(engine: VectorEngine, space: VectorSpace, m: Option[Int], efConstruction: Option[Int]): VectorOptions =
    new VectorOptions(engine, space, m, efConstruction)
