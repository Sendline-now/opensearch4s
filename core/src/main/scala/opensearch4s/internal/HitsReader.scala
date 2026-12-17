package opensearch4s.internal

import com.github.plokhotnyuk.jsoniter_scala.core.JsonReader

import opensearch4s.results.DocumentVersion
import opensearch4s.search.{Cursor, Hit, Total}
import opensearch4s.json.{JsonCodec, JsonError, JsonFields, RawJson}

private[opensearch4s] final case class Hits[A](hits: List[Hit[A]], total: Option[Total], maxScore: Option[Double])

private[opensearch4s] object HitsReader:
  private val Highlights = JsonCodec[Map[String, List[String]]]
  private val Names      = JsonCodec[List[String]]

  def topHits[A](in: JsonReader, sort: Int)(using JsonCodec[A]): List[Hit[A]] =
    var found = List.empty[Hit[A]]
    JsonFields.foreach(in)(length => if in.isCharBufEqualsTo(length, "hits") then found = read(in, sort).hits else in.skip())
    found

  def read[A](in: JsonReader, sort: Int)(using JsonCodec[A]): Hits[A] =
    val hits     = List.newBuilder[Hit[A]]
    var total    = Option.empty[Total]
    var maxScore = Option.empty[Double]

    JsonFields.foreach(in) { length =>
      if in.isCharBufEqualsTo(length, "hits")
      then
        var position = 0
        JsonFields.foreachElement(in) {
          hits.addOne(JsonError.under("hits")(JsonError.under(position.toString)(readHit(in, sort)))): Unit
          position += 1
        }
      else if in.isCharBufEqualsTo(length, "total")
      then total = Some(readTotal(in))
      else if in.isCharBufEqualsTo(length, "max_score")
      then maxScore = JsonFields.nullable(in)(_.readDouble())
      else in.skip()
    }

    Hits(hits.result(), total, maxScore)
  end read

  private def readHit[A](in: JsonReader, sort: Int)(using codec: JsonCodec[A]): Hit[A] =
    var id          = ""
    var index       = ""
    var score       = Option.empty[Double]
    var document    = Option.empty[A]
    var seqNo       = -1L
    var primaryTerm = -1L
    var cursor      = Option.empty[Cursor]
    var highlights  = Map.empty[String, List[String]]
    var matched     = List.empty[String]
    var raw         = Map.empty[String, RawJson]

    JsonFields.foreachOr(in) { length =>
      var isKnown = true
      if in.isCharBufEqualsTo(length, "_id") then id = in.readString(null)
      else if in.isCharBufEqualsTo(length, "_index") then index = in.readString(null)
      else if in.isCharBufEqualsTo(length, "_score") then score = JsonFields.nullable(in)(_.readDouble())
      else if in.isCharBufEqualsTo(length, "_source") then document = Some(JsonError.under("_source")(codec.decode(in)))
      else if in.isCharBufEqualsTo(length, "_seq_no") then seqNo = in.readLong()
      else if in.isCharBufEqualsTo(length, "_primary_term") then primaryTerm = in.readLong()
      else if in.isCharBufEqualsTo(length, "sort") then cursor = Some(Cursor(RawJson.codec.decode(in), sort))
      else if in.isCharBufEqualsTo(length, "highlight") then highlights = Highlights.decode(in)
      else if in.isCharBufEqualsTo(length, "matched_queries") then matched = Names.decode(in)
      else isKnown = false
      isKnown
    }(name => raw = raw.updated(name, RawJson.codec.decode(in)))

    Hit(
      id = id,
      index = index,
      score = score,
      document = document.getOrElse(throw JsonError.missing("_source")),
      version = Option.when(seqNo >= 0)(DocumentVersion(seqNo, primaryTerm)),
      cursor = cursor,
      highlights = highlights,
      matchedQueries = matched,
      raw = raw,
    )
  end readHit

  private def readTotal(in: JsonReader): Total =
    var value = 0L
    var exact = true

    JsonFields.foreach(in) { length =>
      if in.isCharBufEqualsTo(length, "value") then value = in.readLong()
      else if in.isCharBufEqualsTo(length, "relation") then exact = in.readString(null) == "eq"
      else in.skip()
    }

    Total(value, exact)
  end readTotal
