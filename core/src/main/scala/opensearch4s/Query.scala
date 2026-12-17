package opensearch4s

import scala.annotation.targetName

import opensearch4s.json.RawJson
import opensearch4s.internal.{Encoded, QueryWriter}
import opensearch4s.fields.{Bounds, Distance, SearchedField}

enum Query[E]:
  private[opensearch4s] case MatchAll()
  private[opensearch4s] case MatchNone()
  private[opensearch4s] case Exists(path: String)
  private[opensearch4s] case Ids(values: Vector[String])
  private[opensearch4s] case Term(path: String, value: Encoded)
  private[opensearch4s] case Terms(path: String, values: Vector[Encoded])
  private[opensearch4s] case Range(path: String, bounds: Bounds[Encoded])
  private[opensearch4s] case Prefix(path: String, text: String, caseInsensitive: Boolean)
  private[opensearch4s] case Wildcard(path: String, pattern: String, caseInsensitive: Boolean)
  private[opensearch4s] case Regexp(path: String, pattern: String)
  private[opensearch4s] case Match(path: String, text: String, options: MatchOptions)
  private[opensearch4s] case MatchPhrase(path: String, text: String, slop: Int)
  private[opensearch4s] case MatchPhrasePrefix(path: String, text: String, maxExpansions: Int)
  private[opensearch4s] case MultiMatch(fields: Vector[SearchedField[E]], text: String, options: MatchOptions, how: MultiMatchType)
  private[opensearch4s] case SimpleQueryString(text: String, fields: Vector[SearchedField[E]], options: MatchOptions)
  private[opensearch4s] case GeoDistance(path: String, center: GeoPoint, distance: Distance)
  private[opensearch4s] case GeoBoundingBox(path: String, topLeft: GeoPoint, bottomRight: GeoPoint)
  private[opensearch4s] case Nearest(path: String, vector: Vector[Float], k: Int, filter: Option[Query[E]])
  private[opensearch4s] case Bool(must: Vector[Query[E]], filter: Vector[Query[E]], should: Vector[Query[E]], mustNot: Vector[Query[E]], minimumShouldMatch: Option[Int])
  private[opensearch4s] case ConstantScore(query: Query[E])
  private[opensearch4s] case DisMax(queries: Vector[Query[E]], tieBreaker: Double)
  private[opensearch4s] case FunctionScore(query: Query[E], functions: Vector[ScoreFunction[E]], scoreMode: ScoreMode, boostMode: BoostMode)
  private[opensearch4s] case Scripted(script: Script)
  private[opensearch4s] case Raw(body: RawJson)
  private[opensearch4s] case Tuned(query: Query[E], boost: Option[Double], name: Option[String])
  private[opensearch4s] case Nested[A, B](at: String, query: Query[B], score: NestedScore) extends Query[A]
  private[opensearch4s] case Within[A, B](at: String, query: Query[B])                     extends Query[A]

  @targetName("and")
  def &&(other: Query[E]): Query[E] = Query.and(this, other)

  @targetName("or")
  def ||(other: Query[E]): Query[E] = Query.or(this, other)

  @targetName("not")
  def unary_! : Query[E] = Query.not(this)

  def filteredBy(condition: Query[E]): Query[E] = Query.bool(must = List(this), filter = List(condition))

  def constantScore: Query[E] = ConstantScore(this)

  def boosted(boost: Double): Query[E] =
    this match
      case Tuned(query, _, name) => Tuned(query, Some(boost), name)
      case other                 => Tuned(other, Some(boost), None)

  def named(name: String): Query[E] =
    this match
      case Tuned(query, boost, _) => Tuned(query, boost, Some(name))
      case other                  => Tuned(other, None, Some(name))

  def scoredBy(functions: ScoreFunction[E]*): Query[E] = FunctionScore(this, functions.toVector, ScoreMode.Multiply, BoostMode.Multiply)

  def json: RawJson = RawJson.written(QueryWriter.write(_, this, ""))

object Query:

  def all[E]: Query[E]  = MatchAll()
  def none[E]: Query[E] = MatchNone()

  def ids[E](values: Iterable[String]): Query[E] = if values.isEmpty then MatchNone() else Ids(values.toVector)

  def allOf[E](queries: Iterable[Query[E]]): Query[E] = queries.foldLeft(all[E])(and)

  def anyOf[E](queries: Iterable[Query[E]]): Query[E] = queries.foldLeft(none[E])(or)

  def bool[E](
      must: Iterable[Query[E]] = Nil,
      filter: Iterable[Query[E]] = Nil,
      should: Iterable[Query[E]] = Nil,
      mustNot: Iterable[Query[E]] = Nil,
      minimumShouldMatch: Option[Int] = None,
  ): Query[E] = Bool(must.toVector, filter.toVector, should.toVector, mustNot.toVector, minimumShouldMatch)

  def multiMatch[E](first: SearchedField[E], rest: SearchedField[E]*)(
      text: String,
      how: MultiMatchType = MultiMatchType.BestFields,
      configure: MatchOptions => MatchOptions = identity,
  ): Query[E] = MultiMatch(first +: rest.toVector, text, configure(MatchOptions.Default), how)

  def simpleQueryString[E](first: SearchedField[E], rest: SearchedField[E]*)(text: String, configure: MatchOptions => MatchOptions = identity): Query[E] =
    SimpleQueryString(text, first +: rest.toVector, configure(MatchOptions.Default))

  def disMax[E](queries: Iterable[Query[E]], tieBreaker: Double = 0.0): Query[E] = DisMax(queries.toVector, tieBreaker)

  def script[E](script: Script): Query[E] = Scripted(script)

  def raw[E](json: RawJson): Query[E] = Raw(json)

  def escapeWildcards(text: String): String = text.flatMap {
    case special @ ('*' | '?' | '\\') => s"\\$special"
    case plain                        => plain.toString
  }

  private def and[E](left: Query[E], right: Query[E]): Query[E] =
    (left, right) match
      case (MatchAll(), other)                 => other
      case (other, MatchAll())                 => other
      case (MatchNone(), _) | (_, MatchNone()) => MatchNone()
      case _                                   =>
        val (must, mustNot)   = conjunctionOf(left)
        val (more, moreNever) = conjunctionOf(right)
        Bool(must ++ more, Vector.empty, Vector.empty, mustNot ++ moreNever, None)

  private def or[E](left: Query[E], right: Query[E]): Query[E] =
    (left, right) match
      case (MatchNone(), other)              => other
      case (other, MatchNone())              => other
      case (MatchAll(), _) | (_, MatchAll()) => MatchAll()
      case _                                 => Bool(Vector.empty, Vector.empty, alternativesOf(left) ++ alternativesOf(right), Vector.empty, Some(1))

  private def not[E](query: Query[E]): Query[E] =
    query match
      case MatchAll()                                                => MatchNone()
      case MatchNone()                                               => MatchAll()
      case Bool(Vector(), Vector(), Vector(), Vector(negated), None) => negated
      case other                                                     => Bool(Vector.empty, Vector.empty, Vector.empty, Vector(other), None)

  private def conjunctionOf[E](query: Query[E]): (Vector[Query[E]], Vector[Query[E]]) =
    query match
      case Bool(must, Vector(), Vector(), mustNot, None) => (must, mustNot)
      case other                                         => (Vector(other), Vector.empty)

  private def alternativesOf[E](query: Query[E]): Vector[Query[E]] =
    query match
      case Bool(Vector(), Vector(), should, Vector(), Some(1)) => should
      case other                                               => Vector(other)
