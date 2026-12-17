package opensearch4s.internal

import com.github.plokhotnyuk.jsoniter_scala.core.JsonReader

import opensearch4s.ErrorDetails
import opensearch4s.json.{JsonCodec, JsonError, JsonFields}
import opensearch4s.results.{BulkFailure, BulkResult, BulkWritten, ByQueryResult, DocumentVersion, Versioned, WriteOutcome, Written}

private[opensearch4s] final case class ByQueryAnswer(result: ByQueryResult, failures: Vector[ErrorDetails], timedOut: Boolean)

private[opensearch4s] object WriteReader:

  def written(in: JsonReader): Written = readItem(in)._1

  def acknowledged(in: JsonReader): Boolean =
    var answer = Option.empty[Boolean]
    JsonFields.foreach(in)(length => if in.isCharBufEqualsTo(length, "acknowledged") then answer = Some(in.readBoolean()) else in.skip())
    answer.getOrElse(throw JsonError.missing("acknowledged"))

  def refreshed(in: JsonReader): Unit =
    var isAnswer = false

    JsonFields.foreach(in) { length =>
      isAnswer ||= in.isCharBufEqualsTo(length, "_shards")
      in.skip()
    }

    if !isAnswer then throw JsonError.missing("_shards")
  end refreshed

  def found[A](in: JsonReader)(using codec: JsonCodec[A]): Option[Versioned[A]] =
    var document = Option.empty[A]
    var isFound  = Option.empty[Boolean]
    var seqNo    = 0L
    var term     = 0L

    JsonFields.foreach(in) { length =>
      if in.isCharBufEqualsTo(length, "_source") then document = Some(JsonError.under("_source")(codec.decode(in)))
      else if in.isCharBufEqualsTo(length, "_seq_no") then seqNo = in.readLong()
      else if in.isCharBufEqualsTo(length, "_primary_term") then term = in.readLong()
      else if in.isCharBufEqualsTo(length, "found") then isFound = Some(in.readBoolean())
      else in.skip()
    }

    sourceOf(document, isFound).map(Versioned(_, DocumentVersion(seqNo, term)))
  end found

  private def sourceOf[A](document: Option[A], isFound: Option[Boolean]): Option[A] =
    (document, isFound) match
      case (_, None)          => throw JsonError.missing("found")
      case (None, Some(true)) => throw JsonError.missing("_source")
      case _                  => document

  def foundMany[A](in: JsonReader, asked: Int)(using JsonCodec[A]): Vector[Either[ErrorDetails, Option[A]]] =
    val documents = Vector.newBuilder[Either[ErrorDetails, Option[A]]]

    JsonFields.foreach(in) { length =>
      if in.isCharBufEqualsTo(length, "docs")
      then
        var position = 0
        JsonFields.foreachElement(in) {
          documents.addOne(JsonError.under(position.toString)(readFound(in))): Unit
          position += 1
        }
      else in.skip()
    }

    val answers = documents.result()
    requireAll("docs", answers.size, asked)
    answers
  end foundMany

  private def requireAll(name: String, answers: Int, asked: Int): Unit =
    if answers != asked then throw JsonError(s"$asked answers were expected in '$name', not $answers")

  private def readFound[A](in: JsonReader)(using codec: JsonCodec[A]): Either[ErrorDetails, Option[A]] =
    var document = Option.empty[A]
    var isFound  = Option.empty[Boolean]
    var error    = Option.empty[ErrorDetails]

    JsonFields.foreach(in) { length =>
      if in.isCharBufEqualsTo(length, "_source") then document = Some(JsonError.under("_source")(codec.decode(in)))
      else if in.isCharBufEqualsTo(length, "found") then isFound = Some(in.readBoolean())
      else if in.isCharBufEqualsTo(length, "error") then error = Some(ErrorReader.readItemError(in))
      else in.skip()
    }

    error.toLeft(sourceOf(document, isFound))
  end readFound

  def bulk(in: JsonReader, positions: Vector[Int]): BulkResult =
    var position = 0
    val written  = Vector.newBuilder[BulkWritten]
    val failures = Vector.newBuilder[BulkFailure]

    JsonFields.foreach(in) { length =>
      if in.isCharBufEqualsTo(length, "items")
      then
        JsonFields.foreachElement(in) {
          if position == positions.size then throw JsonError(s"more answers than the ${positions.size} commands sent")
          JsonFields.foreach(in) { _ =>
            readItem(in) match
              case (_, id, Some(error)) => failures.addOne(BulkFailure(positions(position), id, error)): Unit
              case (done, _, None)      => written.addOne(BulkWritten(positions(position), done)): Unit
          }
          position += 1
        }
      else in.skip()
    }

    val result = BulkResult(written.result(), failures.result())
    requireAll("items", result.written.size + result.failures.size, positions.size)
    result
  end bulk

  def byQuery(in: JsonReader): Option[ByQueryAnswer] =
    var result   = ByQueryResult(0, 0, 0, 0)
    var counted  = false
    var timedOut = false
    val failures = Vector.newBuilder[ErrorDetails]

    JsonFields.foreach(in) { length =>
      if in.isCharBufEqualsTo(length, "total")
      then
        counted = true
        result = result.copy(total = in.readLong())
      else if in.isCharBufEqualsTo(length, "timed_out") then timedOut = in.readBoolean()
      else if in.isCharBufEqualsTo(length, "updated") then result = result.copy(updated = in.readLong())
      else if in.isCharBufEqualsTo(length, "deleted") then result = result.copy(deleted = in.readLong())
      else if in.isCharBufEqualsTo(length, "version_conflicts") then result = result.copy(versionConflicts = in.readLong())
      else if in.isCharBufEqualsTo(length, "failures") then JsonFields.foreachElement(in)(readFailure(in).foreach(failures.addOne))
      else in.skip()
    }

    Option.when(counted)(ByQueryAnswer(result, failures.result(), timedOut))
  end byQuery

  private def readFailure(in: JsonReader): Option[ErrorDetails] =
    var status = 500
    var error  = Option.empty[ErrorDetails]

    JsonFields.foreach(in) { length =>
      if in.isCharBufEqualsTo(length, "status") then status = in.readInt()
      else if in.isCharBufEqualsTo(length, "cause") || in.isCharBufEqualsTo(length, "reason") then error = Some(ErrorReader.readError(in, status))
      else in.skip()
    }

    error.map(_.copy(status = status))
  end readFailure

  private def readItem(in: JsonReader): (Written, Option[String], Option[ErrorDetails]) =
    var id      = Option.empty[String]
    var outcome = Option.empty[WriteOutcome]
    var seqNo   = -1L
    var term    = 0L
    var status  = 0
    var error   = Option.empty[ErrorDetails]

    JsonFields.foreach(in) { length =>
      if in.isCharBufEqualsTo(length, "_id") then id = JsonFields.nullable(in)(_.readString(null))
      else if in.isCharBufEqualsTo(length, "result") then outcome = Some(outcomeOf(in.readString(null)))
      else if in.isCharBufEqualsTo(length, "_seq_no") then seqNo = in.readLong()
      else if in.isCharBufEqualsTo(length, "_primary_term") then term = in.readLong()
      else if in.isCharBufEqualsTo(length, "status") then status = in.readInt()
      else if in.isCharBufEqualsTo(length, "error") then error = Some(ErrorReader.readError(in, status))
      else in.skip()
    }

    if outcome.isEmpty && error.isEmpty then throw JsonError.missing("result")

    (Written(id.getOrElse(""), outcome.getOrElse(WriteOutcome.Unchanged), Option.when(seqNo >= 0)(DocumentVersion(seqNo, term))), id, error.map(_.copy(status = status)))
  end readItem

  private def outcomeOf(result: String): WriteOutcome =
    result match
      case "created"   => WriteOutcome.Created
      case "updated"   => WriteOutcome.Updated
      case "deleted"   => WriteOutcome.Deleted
      case "not_found" => WriteOutcome.Missing
      case _           => WriteOutcome.Unchanged
