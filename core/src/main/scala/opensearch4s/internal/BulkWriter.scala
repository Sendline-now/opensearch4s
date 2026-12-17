package opensearch4s.internal

import java.io.ByteArrayOutputStream

import com.github.plokhotnyuk.jsoniter_scala.core.JsonWriter

import opensearch4s.json.JsonBytes
import opensearch4s.internal.JsonOut.*
import opensearch4s.{BulkCommand, IndexDefinition}

private[opensearch4s] object BulkWriter:
  private val NewLine      = '\n'.toInt
  private val BytesPerLine = 256

  def write[A, Id](definition: IndexDefinition[A, Id], commands: Vector[BulkCommand[A, Id]], from: Int, maxBytes: Int, conflictRetries: Int): (Array[Byte], Int) =
    val out   = Lines(math.min(maxBytes.toLong, (commands.size - from).toLong * 2 * BytesPerLine).toInt)
    var until = from
    var fits  = true

    while fits && until < commands.size
    do
      val before = out.size
      writeCommand(out, definition, commands(until), conflictRetries)

      if before > 0 && out.size > maxBytes
      then
        out.cutTo(before)
        fits = false
      else until += 1
    end while

    (out.toByteArray, until)
  end write

  private def writeCommand[A, Id](out: Lines, definition: IndexDefinition[A, Id], command: BulkCommand[A, Id], conflictRetries: Int): Unit =
    def action(kind: String, id: Option[Id], retries: Boolean = false, version: Option[Long] = None): Unit =
      out.line { writer =>
        writer.obj {
          writer.obj(kind) {
            id.foreach(value => writer.field("_id", definition.idText(value)))
            if retries then writer.field("retry_on_conflict", conflictRetries)
            version.foreach { number =>
              writer.field("version", number)
              writer.field("version_type", "external")
            }
          }
        }
      }

    command match
      case BulkCommand.Save(document) =>
        action("index", definition.idOf(document))
        out.line(definition.fieldsCodec.encode(_, document))

      case BulkCommand.SaveVersion(document, version) =>
        action("index", Some(knownId(definition, document)), version = Some(version))
        out.line(definition.fieldsCodec.encode(_, document))

      case BulkCommand.Insert(document) =>
        action("create", definition.idOf(document))
        out.line(definition.fieldsCodec.encode(_, document))

      case BulkCommand.Update(id, change) =>
        action("update", Some(id), retries = true)
        out.line(writer => writer.obj(change.write(writer)))

      case BulkCommand.Upsert(document, change) =>
        action("update", Some(knownId(definition, document)), retries = true)
        out.line(writer => writer.obj(writeUpsert(writer, definition, document, change)))

      case BulkCommand.Delete(id)                 => action("delete", Some(id))
      case BulkCommand.DeleteVersion(id, version) => action("delete", Some(id), version = Some(version))
  end writeCommand

  private final class Lines(expected: Int) extends ByteArrayOutputStream(expected):

    def line(write: JsonWriter => Unit): Unit =
      val start = count
      JsonBytes.writeTo(this)(write)
      joinFrom(start)
      this.write(NewLine)

    def cutTo(length: Int): Unit = count = length

    private def joinFrom(start: Int): Unit =
      var i = start
      while i < count
      do
        if buf(i) == NewLine then buf(i) = ' '
        i += 1
    end joinFrom
  end Lines

  def knownId[A, Id](definition: IndexDefinition[A, Id], document: A): Id =
    definition.idOf(document).getOrElse(throw IllegalArgumentException(s"${definition.indexName} is a KeylessIndex, so a document has no id of its own"))

  def writeUpsert[A, Id](out: JsonWriter, definition: IndexDefinition[A, Id], document: A, change: opensearch4s.Update[A]): Unit =
    change.write(out)
    out.writeKey("upsert")
    definition.fieldsCodec.encode(out, document)
