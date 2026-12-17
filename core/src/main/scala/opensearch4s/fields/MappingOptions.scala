package opensearch4s.fields

import opensearch4s.json.{JsonCodec, RawJson}

sealed abstract class MappingOptions[Self] private[fields] (private[opensearch4s] val params: Vector[(String, RawJson)]):
  protected def copy(params: Vector[(String, RawJson)]): Self

  def param(name: String, value: RawJson): Self = copy(params.filterNot(_._1 == name) :+ (name, value))

  protected def set[A](name: String, value: A)(using JsonCodec[A]): Self = param(name, RawJson.of(value))

  def indexed(value: Boolean): Self = set("index", value)

sealed abstract class ColumnOptions[Self] private[fields] (values: Vector[(String, RawJson)]) extends MappingOptions[Self](values):
  def docValues(value: Boolean): Self = set("doc_values", value)

final class TextOptions private[fields] (values: Vector[(String, RawJson)]) extends MappingOptions[TextOptions](values):
  protected def copy(params: Vector[(String, RawJson)]): TextOptions = new TextOptions(params)

  def analyzer(name: String): TextOptions       = set("analyzer", name)
  def searchAnalyzer(name: String): TextOptions = set("search_analyzer", name)
  def norms(value: Boolean): TextOptions        = set("norms", value)

final class KeywordOptions private[fields] (values: Vector[(String, RawJson)]) extends ColumnOptions[KeywordOptions](values):
  protected def copy(params: Vector[(String, RawJson)]): KeywordOptions = new KeywordOptions(params)

  def normalizer(name: String): KeywordOptions     = set("normalizer", name)
  def ignoreAbove(characters: Int): KeywordOptions = set("ignore_above", characters)

final class NumberOptions private[fields] (values: Vector[(String, RawJson)]) extends ColumnOptions[NumberOptions](values):
  protected def copy(params: Vector[(String, RawJson)]): NumberOptions = new NumberOptions(params)

final class DateOptions private[fields] (values: Vector[(String, RawJson)]) extends ColumnOptions[DateOptions](values):
  protected def copy(params: Vector[(String, RawJson)]): DateOptions = new DateOptions(params)

  def format(pattern: String): DateOptions = set("format", pattern)
  def nanoseconds: DateOptions             = copy(params.filterNot(_._1 == "type") :+ MappingOptions.Nanoseconds)

final class SimpleOptions private[fields] (values: Vector[(String, RawJson)]) extends ColumnOptions[SimpleOptions](values):
  protected def copy(params: Vector[(String, RawJson)]): SimpleOptions = new SimpleOptions(params)

private[fields] object MappingOptions:
  val Nanoseconds: (String, RawJson) = ("type", RawJson.of("date_nanos"))

  val text: TextOptions       = new TextOptions(Vector.empty)
  val keyword: KeywordOptions = new KeywordOptions(Vector.empty)
  val number: NumberOptions   = new NumberOptions(Vector.empty)
  val date: DateOptions       = new DateOptions(Vector.empty)
  val simple: SimpleOptions   = new SimpleOptions(Vector.empty)
