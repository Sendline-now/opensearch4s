package opensearch4s.internal

import com.github.plokhotnyuk.jsoniter_scala.core.JsonReader

import opensearch4s.aggregations.SubAggs
import opensearch4s.{ErrorDetails, OpenSearchError}
import opensearch4s.json.{JsonBytes, JsonCodec, JsonError, JsonFields, RawJson}

private[opensearch4s] final case class Shards(total: Int, successful: Int, failed: Int, reason: Option[ErrorDetails.Cause]):
  def isPartial: Boolean = failed > 0 || successful < total

private[opensearch4s] final case class SearchAnswer[A, R](hits: Hits[A], aggs: Option[R], took: Long, timedOut: Boolean, shards: Shards, raw: Map[String, RawJson]):
  def isPartial: Boolean = timedOut || shards.isPartial

  def partialError: OpenSearchError = OpenSearchError.PartialResults(timedOut, shards.reason)

private[opensearch4s] object SearchReader:
  private val Found    = JsonError("the scroll id is found")
  private val NoShards = Shards(0, 0, 0, None)

  def read[A, R](in: JsonReader, aggs: SubAggs[?, R], sort: Int)(using JsonCodec[A]): SearchAnswer[A, R] =
    var hits     = Option.empty[Hits[A]]
    var results  = if aggs.isEmpty then Some(EmptyTuple.asInstanceOf[R]) else None
    var took     = 0L
    var timedOut = false
    var shards   = NoShards
    var raw      = Map.empty[String, RawJson]

    JsonFields.foreachOr(in) { length =>
      var isKnown = true
      if in.isCharBufEqualsTo(length, "hits") then hits = Some(JsonError.under("hits")(HitsReader.read(in, sort)))
      else if in.isCharBufEqualsTo(length, "aggregations") then results = Some(JsonError.under("aggregations")(aggs.readObject(in)))
      else if in.isCharBufEqualsTo(length, "took") then took = in.readLong()
      else if in.isCharBufEqualsTo(length, "timed_out") then timedOut = in.readBoolean()
      else if in.isCharBufEqualsTo(length, "_shards") then shards = readShards(in)
      else if in.isCharBufEqualsTo(length, "_scroll_id") then in.skip()
      else isKnown = false
      isKnown
    }(name => raw = raw.updated(name, RawJson.codec.decode(in)))

    SearchAnswer(hits.getOrElse(throw JsonError.missing("hits")), results, took, timedOut, shards, raw)
  end read

  def attempting[A](codec: JsonCodec[A]): JsonCodec[Either[JsonError, A]] =
    JsonCodec.instance(
      (out, document) => document.foreach(codec.encode(out, _)),
      in =>
        val source = RawJson.codec.decode(in)
        try Right(source.as[A](using codec))
        catch case error: JsonError => Left(error),
    )

  def scrollIdOf(body: Array[Byte]): Option[String] =
    var scrollId = Option.empty[String]

    try
      JsonBytes.readWith(body) { in =>
        JsonFields.foreach(in) { length =>
          if in.isCharBufEqualsTo(length, "_scroll_id")
          then
            scrollId = Some(in.readString(null))
            throw Found
          else in.skip()
        }
      }
    catch case _: JsonError => ()

    scrollId
  end scrollIdOf

  def readCount(in: JsonReader): (Long, Shards) =
    var count  = Option.empty[Long]
    var shards = NoShards

    JsonFields.foreach(in) { length =>
      if in.isCharBufEqualsTo(length, "count") then count = Some(in.readLong())
      else if in.isCharBufEqualsTo(length, "_shards") then shards = readShards(in)
      else in.skip()
    }

    (count.getOrElse(throw JsonError.missing("count")), shards)
  end readCount

  private def readShards(in: JsonReader): Shards =
    var shards = NoShards

    JsonFields.foreach(in) { length =>
      if in.isCharBufEqualsTo(length, "total") then shards = shards.copy(total = in.readInt())
      else if in.isCharBufEqualsTo(length, "successful") then shards = shards.copy(successful = in.readInt())
      else if in.isCharBufEqualsTo(length, "failed") then shards = shards.copy(failed = in.readInt())
      else if in.isCharBufEqualsTo(length, "failures") then JsonFields.foreachElement(in) { shards = shards.copy(reason = shards.reason.orElse(readFailure(in))) }
      else in.skip()
    }

    shards
  end readShards

  private def readFailure(in: JsonReader): Option[ErrorDetails.Cause] =
    var cause = Option.empty[ErrorDetails.Cause]
    JsonFields.foreach(in)(length => if in.isCharBufEqualsTo(length, "reason") then cause = Some(ErrorReader.readCause(in)) else in.skip())
    cause
