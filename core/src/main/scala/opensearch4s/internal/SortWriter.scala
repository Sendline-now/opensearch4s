package opensearch4s.internal

import com.github.plokhotnyuk.jsoniter_scala.core.JsonWriter

import opensearch4s.json.JsonBytes
import opensearch4s.{Sort, SortMode}
import opensearch4s.internal.JsonOut.*

private[opensearch4s] object SortWriter:
  private val AbsentField = "opensearch4s.absent"

  def writeAll[E](out: JsonWriter, sorts: Vector[Sort[E]], prefix: String): Unit =
    if sorts.nonEmpty
    then
      out.arr("sort") {
        if sorts.head.isBrokenAsFirst then writeConstant(out)
        sorts.foreach(write(out, _, prefix, None, None))
      }

  def keyOf[E](sorts: Vector[Sort[E]]): Int =
    if sorts.isEmpty then 0 else JsonBytes.writeWith(out => out.obj(writeAll(out, sorts, ""))).toSeq.hashCode

  private def writeConstant(out: JsonWriter): Unit =
    out.obj {
      out.obj(AbsentField) {
        out.field("order", "asc")
        out.field("unmapped_type", "long")
      }
    }

  private def write[E](out: JsonWriter, sort: Sort[E], prefix: String, nestedAt: Option[String], outerMode: Option[SortMode]): Unit =
    def tail(ownMode: Option[SortMode]): Unit =
      outerMode.orElse(ownMode).foreach(mode => out.field("mode", mode.rendered))
      nestedAt.foreach { path =>
        out.obj("nested")(out.field("path", path))
      }

    sort match
      case Sort.Score()      => out.writeVal("_score")
      case Sort.IndexOrder() => out.writeVal("_doc")

      case Sort.Field(path, descending, missingFirst, mode, _) =>
        out.obj {
          out.obj(prefix + path) {
            out.field("order", orderOf(descending))
            if missingFirst then out.field("missing", "_first")
            tail(mode)
          }
        }

      case Sort.Distance(path, from, descending) =>
        out.obj {
          out.obj("_geo_distance") {
            QueryWriter.writePoint(out, prefix + path, from)
            out.field("order", orderOf(descending))
            out.field("unit", "m")
            tail(None)
          }
        }

      case Sort.Nested(path, by, mode) => write(out, by, s"$prefix$path.", Some(prefix + path), outerMode.orElse(Some(mode)))
  end write

  private def orderOf(descending: Boolean): String = if descending then "desc" else "asc"
