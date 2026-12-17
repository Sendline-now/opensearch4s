package opensearch4s.search

import com.github.plokhotnyuk.jsoniter_scala.core.JsonWriter

import opensearch4s.fields.Field
import opensearch4s.internal.JsonOut.*

final class Highlight[E] private (paths: Vector[String], tags: Option[(String, String)], fragments: Option[(Int, Int)], isEscaped: Boolean):
  def withTags(open: String, close: String): Highlight[E]      = new Highlight(paths, Some((open, close)), fragments, isEscaped)
  def withFragments(count: Int, characters: Int): Highlight[E] = new Highlight(paths, tags, Some((count, characters)), isEscaped)
  def withWholeField: Highlight[E]                             = new Highlight(paths, tags, Some((0, 0)), isEscaped)
  def escapingHtml: Highlight[E]                               = new Highlight(paths, tags, fragments, isEscaped = true)

  private[opensearch4s] def write(out: JsonWriter): Unit =
    out.obj("highlight") {
      if isEscaped then out.field("encoder", "html")
      tags.foreach { (open, close) =>
        out.strings("pre_tags", List(open))
        out.strings("post_tags", List(close))
      }
      fragments.foreach { (count, characters) =>
        out.field("number_of_fragments", count)
        if count > 0 then out.field("fragment_size", characters)
      }
      out.obj("fields")(paths.foreach(path => out.obj(path)(())))
    }

object Highlight:
  def of[E](first: Field[E, String], rest: Field[E, String]*): Highlight[E] = new Highlight((first +: rest.toVector).map(_.path), None, None, isEscaped = false)
