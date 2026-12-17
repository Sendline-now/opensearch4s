package opensearch4s.internal

import com.github.plokhotnyuk.jsoniter_scala.core.JsonWriter

import opensearch4s.json.JsonCodec
import opensearch4s.internal.JsonOut.*
import opensearch4s.fields.{Bounds, SearchedField}
import opensearch4s.{GeoPoint, MatchOptions, Query, ScoreFunction}

private[opensearch4s] object QueryWriter:

  def write[E](out: JsonWriter, query: Query[E], prefix: String): Unit = write(out, query, prefix, None, None)

  private def write[E](out: JsonWriter, query: Query[E], prefix: String, boost: Option[Double], name: Option[String]): Unit =
    def tuning(): Unit =
      boost.foreach(out.field("boost", _))
      name.foreach(out.field("_name", _))

    inline def leaf(kind: String, path: String)(inline body: Unit): Unit =
      out.obj {
        out.obj(kind) {
          out.obj(prefix + path) {
            body
            tuning()
          }
        }
      }

    inline def whole(kind: String)(inline body: Unit): Unit =
      out.obj {
        out.obj(kind) {
          body
          tuning()
        }
      }

    query match
      case Query.MatchAll()                           => whole("match_all")(())
      case Query.MatchNone()                          => whole("match_none")(())
      case Query.Exists(path)                         => whole("exists")(out.field("field", prefix + path))
      case Query.Ids(values)                          => whole("ids")(out.strings("values", values))
      case Query.Term(path, value)                    => leaf("term", path)(out.field("value", value))
      case Query.Terms(path, values)                  => whole("terms")(out.arr(prefix + path)(values.foreach(_.write(out))))
      case Query.Range(path, bounds)                  => leaf("range", path)(writeBounds(out, bounds))
      case Query.Regexp(path, pattern)                => leaf("regexp", path)(out.field("value", pattern))
      case Query.Prefix(path, text, insensitive)      => leaf("prefix", path)(writePattern(out, text, insensitive))
      case Query.Wildcard(path, pattern, insensitive) => leaf("wildcard", path)(writePattern(out, pattern, insensitive))

      case Query.Match(path, text, options) =>
        leaf("match", path) {
          out.field("query", text)
          writeOptions(out, options)
        }

      case Query.MatchPhrase(path, text, slop) =>
        leaf("match_phrase", path) {
          out.field("query", text)
          if slop > 0 then out.field("slop", slop)
        }

      case Query.MatchPhrasePrefix(path, text, maxExpansions) =>
        leaf("match_phrase_prefix", path) {
          out.field("query", text)
          out.field("max_expansions", maxExpansions)
        }

      case Query.MultiMatch(fields, text, options, how) =>
        whole("multi_match") {
          out.field("query", text)
          out.strings("fields", fields.map(boostedName(_, prefix)))
          out.field("type", how.rendered)
          writeOptions(out, options)
        }

      case Query.SimpleQueryString(text, fields, options) =>
        whole("simple_query_string") {
          out.field("query", text)
          out.strings("fields", fields.map(boostedName(_, prefix)))
          if options.allTerms then out.field("default_operator", "and")
          options.minimumShouldMatch.foreach(out.field("minimum_should_match", _))
          options.analyzer.foreach(out.field("analyzer", _))
        }

      case Query.GeoDistance(path, center, distance) =>
        whole("geo_distance") {
          out.field("distance", distance.rendered)
          writePoint(out, prefix + path, center)
        }

      case Query.GeoBoundingBox(path, topLeft, bottomRight) =>
        whole("geo_bounding_box") {
          out.obj(prefix + path) {
            writePoint(out, "top_left", topLeft)
            writePoint(out, "bottom_right", bottomRight)
          }
        }

      case Query.Nearest(path, vector, k, filter) =>
        leaf("knn", path) {
          out.arr("vector")(vector.foreach(out.writeVal(_)))
          out.field("k", k)
          filter.foreach { condition =>
            out.writeKey("filter")
            write(out, condition, prefix)
          }
        }

      case Query.Bool(must, filter, should, mustNot, minimumShouldMatch) =>
        whole("bool") {
          writeClauses(out, "must", must, prefix)
          writeClauses(out, "filter", filter, prefix)
          writeClauses(out, "should", should, prefix)
          writeClauses(out, "must_not", mustNot, prefix)
          minimumShouldMatch.foreach(out.field("minimum_should_match", _))
        }

      case Query.ConstantScore(inner) =>
        whole("constant_score") {
          out.writeKey("filter")
          write(out, inner, prefix)
        }

      case Query.DisMax(queries, tieBreaker) =>
        whole("dis_max") {
          out.arr("queries")(queries.foreach(write(out, _, prefix)))
          out.field("tie_breaker", tieBreaker)
        }

      case Query.FunctionScore(inner, functions, scoreMode, boostMode) =>
        whole("function_score") {
          out.writeKey("query")
          write(out, inner, prefix)
          out.arr("functions")(functions.foreach(writeFunction(out, _, prefix)))
          out.field("score_mode", scoreMode.rendered)
          out.field("boost_mode", boostMode.rendered)
        }

      case Query.Scripted(script) =>
        whole("script") {
          out.writeKey("script")
          script.write(out)
        }

      case Query.Nested(path, inner, score) =>
        whole("nested") {
          out.field("path", prefix + path)
          out.writeKey("query")
          write(out, inner, s"$prefix$path.")
          out.field("score_mode", score.rendered)
        }

      case Query.Within(path, inner) => write(out, inner, s"$prefix$path.", boost, name)

      case Query.Tuned(inner, innerBoost, innerName) =>
        val combined = if innerBoost.isDefined && boost.isDefined then Some(innerBoost.get * boost.get) else innerBoost.orElse(boost)
        write(out, inner, prefix, combined, innerName.orElse(name))

      case Query.Raw(json) =>
        if boost.isEmpty && name.isEmpty
        then Encoded(json).write(out)
        else write(out, Query.bool(must = List(query)), prefix, boost, name)
  end write

  def writePoint(out: JsonWriter, key: String, point: GeoPoint): Unit =
    out.writeKey(key)
    JsonCodec[GeoPoint].encode(out, point)

  private def writeBounds(out: JsonWriter, bounds: Bounds[Encoded]): Unit =
    bounds.gt.foreach(out.field("gt", _))
    bounds.gte.foreach(out.field("gte", _))
    bounds.lt.foreach(out.field("lt", _))
    bounds.lte.foreach(out.field("lte", _))

  private def writeClauses[E](out: JsonWriter, key: String, queries: Vector[Query[E]], prefix: String): Unit =
    if queries.nonEmpty then out.arr(key)(queries.foreach(write(out, _, prefix)))

  private def writePattern(out: JsonWriter, pattern: String, caseInsensitive: Boolean): Unit =
    out.field("value", pattern)
    if caseInsensitive then out.field("case_insensitive", true)

  private def writeOptions(out: JsonWriter, options: MatchOptions): Unit =
    if options.allTerms then out.field("operator", "and")
    options.fuzziness.foreach(value => out.field("fuzziness", value.rendered))
    options.minimumShouldMatch.foreach(out.field("minimum_should_match", _))
    options.analyzer.foreach(out.field("analyzer", _))

  private def boostedName(field: SearchedField[?], prefix: String): String =
    if field.weight == 1.0
    then prefix + field.path
    else s"$prefix${field.path}^${field.weight}"

  private def writeFunction[E](out: JsonWriter, function: ScoreFunction[E], prefix: String): Unit =
    out.obj {
      function match
        case ScoreFunction.Weighted(filter, weight) =>
          out.writeKey("filter")
          write(out, filter, prefix)
          out.field("weight", weight)

        case ScoreFunction.FieldValue(path, factor, modifier, missing) =>
          out.obj("field_value_factor") {
            out.field("field", prefix + path)
            out.field("factor", factor)
            out.field("modifier", modifier.rendered)
            out.field("missing", missing)
          }

        case ScoreFunction.Decay(curve, path, origin, scale, decay) =>
          out.obj(curve.rendered) {
            out.obj(prefix + path) {
              out.field("origin", origin)
              out.field("scale", scale)
              out.field("decay", decay)
            }
          }

        case ScoreFunction.Scripted(script) =>
          out.obj("script_score") {
            out.writeKey("script")
            script.write(out)
          }
    }
  end writeFunction
