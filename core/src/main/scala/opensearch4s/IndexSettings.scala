package opensearch4s

import scala.concurrent.duration.FiniteDuration

import com.github.plokhotnyuk.jsoniter_scala.core.JsonWriter

import opensearch4s.json.RawJson
import opensearch4s.internal.Encoded
import opensearch4s.internal.JsonOut.*

final class IndexSettings private (private val values: Vector[(String, Encoded)], private val aliases: Vector[String]):
  def withShards(count: Int): IndexSettings                        = set("number_of_shards", Encoded(count))
  def withReplicas(count: Int): IndexSettings                      = set("number_of_replicas", Encoded(count))
  def withRefreshInterval(interval: FiniteDuration): IndexSettings = set("refresh_interval", Encoded(s"${interval.toMillis}ms"))
  def withoutRefresh: IndexSettings                                = set("refresh_interval", Encoded("-1"))
  def withMaxResultWindow(size: Int): IndexSettings                = set("max_result_window", Encoded(size))
  def withAnalysis(analysis: RawJson): IndexSettings               = set("analysis", Encoded(analysis))
  def withSetting(name: String, value: RawJson): IndexSettings     = set(name, Encoded(value))
  def withAlias(name: String): IndexSettings                       = new IndexSettings(values, aliases.filterNot(_ == name) :+ name)

  private def set(name: String, value: Encoded): IndexSettings = new IndexSettings(values.filterNot(_._1 == name) :+ (name, value), aliases)

  private[opensearch4s] def writeChange(out: JsonWriter): Unit =
    require(aliases.isEmpty, "an existing index gets its aliases with client.updateAliases")
    out.obj(values.foreach((name, value) => out.field(name, value)))

  private[opensearch4s] def write(out: JsonWriter, usesVectors: Boolean): Unit =
    val vectors = usesVectors && !values.exists((name, _) => name == "knn" || name == "index.knn")

    if values.nonEmpty || vectors
    then
      out.obj("settings") {
        if vectors then out.field("knn", true)
        values.foreach((name, value) => out.field(name, value))
      }

    if aliases.nonEmpty then out.obj("aliases")(aliases.foreach(name => out.obj(name)(())))
  end write

object IndexSettings:
  val Default: IndexSettings = new IndexSettings(Vector.empty, Vector.empty)
