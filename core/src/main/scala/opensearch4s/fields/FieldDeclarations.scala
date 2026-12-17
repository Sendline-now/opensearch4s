package opensearch4s.fields

import scala.annotation.{publicInBinary, unused}

import opensearch4s.{Fields, GeoPoint}
import opensearch4s.json.{JsonCodec, RawJson}

final class FieldDeclarations[A] private[opensearch4s] (@publicInBinary private[fields] val codec: JsonCodec[A], registry: MappingNode.Registry):

  inline def text[C, V](inline select: A => C, configure: TextOptions => TextOptions = (options: TextOptions) => options)(using
      ScalarOf[C, V]
  )(using @unused texts: TextType[V]): TextField[A] = addText(FieldMacro.path(select, codec), configure)

  inline def keyword[C, V](inline select: A => C, configure: KeywordOptions => KeywordOptions = (options: KeywordOptions) => options)(using
      ScalarOf[C, V],
      JsonCodec[V],
  ): KeywordField[A, V] = addKeyword(FieldMacro.path(select, codec), configure)

  inline def number[C, V](inline select: A => C, configure: NumberOptions => NumberOptions = (options: NumberOptions) => options)(using
      ScalarOf[C, V]
  )(using NumericType[V], JsonCodec[V]): NumberField[A, V] = addNumber(FieldMacro.path(select, codec), configure)

  inline def scaledFloat[C, V](inline select: A => C, scalingFactor: Double, configure: NumberOptions => NumberOptions = (options: NumberOptions) => options)(using
      ScalarOf[C, V]
  )(using @unused fractions: FractionalType[V], values: JsonCodec[V]): ScaledFloatField[A, V] = addScaledFloat(FieldMacro.path(select, codec), scalingFactor, configure)

  inline def date[C, V](inline select: A => C, configure: DateOptions => DateOptions = (options: DateOptions) => options)(using
      ScalarOf[C, V]
  )(using DateType[V], JsonCodec[V]): DateField[A, V] = addDate(FieldMacro.path(select, codec), configure)

  inline def boolean[C](inline select: A => C, configure: SimpleOptions => SimpleOptions = (options: SimpleOptions) => options)(using
      ScalarOf[C, Boolean]
  ): BooleanField[A, Boolean] = addBoolean(FieldMacro.path(select, codec), configure)

  inline def ip[C, V](inline select: A => C, configure: SimpleOptions => SimpleOptions = (options: SimpleOptions) => options)(using
      ScalarOf[C, V],
      JsonCodec[V],
  ): IpField[A, V] = addIp(FieldMacro.path(select, codec), configure)

  inline def geoPoint[C](inline select: A => C)(using ScalarOf[C, GeoPoint]): GeoPointField[A] = addGeoPoint(FieldMacro.path(select, codec))

  inline def vector[C](inline select: A => C, dimension: Int, configure: VectorOptions => VectorOptions = (options: VectorOptions) => options)(using
      VectorValue[C]
  ): VectorField[A] = addVector(FieldMacro.path(select, codec), dimension, configure)

  inline def obj[C, B](inline select: A => C, inner: Fields[B])(using ScalarOf[C, B]): ObjectField[A, B] = addObject(FieldMacro.path(select, codec), inner)

  inline def nested[C, B](inline select: A => C, inner: Fields[B])(using ScalarOf[C, B]): NestedField[A, B] = addNested(FieldMacro.path(select, codec), inner)

  inline def raw[C](inline select: A => C, mapping: RawJson): RawField[A, C] = addRaw(FieldMacro.path(select, codec), mapping)

  def variant(of: Field[A, ?], name: String): VariantDeclarations[A] = VariantDeclarations(s"${of.path}.$name", name, registry(of.path).variants)

  @publicInBinary private[fields] def addText(path: List[String], configure: TextOptions => TextOptions): TextField[A] =
    TextField(add(path, "text", configure(MappingOptions.text).params))

  @publicInBinary private[fields] def addKeyword[V](path: List[String], configure: KeywordOptions => KeywordOptions)(using codec: JsonCodec[V]): KeywordField[A, V] =
    requireScalar(path)
    KeywordField(add(path, "keyword", configure(MappingOptions.keyword).params))

  @publicInBinary private[fields] def addNumber[V](path: List[String], configure: NumberOptions => NumberOptions)(using
      number: NumericType[V],
      codec: JsonCodec[V]
  ): NumberField[A, V] =
    NumberField(add(path, number.mapping, configure(MappingOptions.number).params))

  @publicInBinary private[fields] def addScaledFloat[V](path: List[String], factor: Double, configure: NumberOptions => NumberOptions)(using
      JsonCodec[V]
  ): ScaledFloatField[A, V] =
    ScaledFloatField(add(path, "scaled_float", ("scaling_factor", RawJson.of(factor)) +: configure(MappingOptions.number).params), factor)

  @publicInBinary private[fields] def addDate[V](path: List[String], configure: DateOptions => DateOptions)(using
      dates: DateType[V],
      codec: JsonCodec[V]
  ): DateField[A, V] =
    val params = configure(MappingOptions.date.format(dates.format)).params
    DateField(add(path, "date", params), isSortedWrongly = params.contains(MappingOptions.Nanoseconds))

  @publicInBinary private[fields] def addBoolean(path: List[String], configure: SimpleOptions => SimpleOptions): BooleanField[A, Boolean] =
    BooleanField(add(path, "boolean", configure(MappingOptions.simple).params), identity)

  @publicInBinary private[fields] def addIp[V](path: List[String], configure: SimpleOptions => SimpleOptions)(using codec: JsonCodec[V]): IpField[A, V] =
    requireScalar(path)
    IpField(add(path, "ip", configure(MappingOptions.simple).params))

  @publicInBinary private[fields] def addGeoPoint(path: List[String]): GeoPointField[A] = GeoPointField(add(path, "geo_point", Vector.empty))

  @publicInBinary private[fields] def addVector(path: List[String], dimension: Int, configure: VectorOptions => VectorOptions): VectorField[A] =
    val params = Vector("dimension" -> RawJson.of(dimension), "method" -> configure(VectorOptions.Default).method)
    VectorField(add(path, "knn_vector", params), dimension)

  @publicInBinary private[fields] def addObject[B](path: List[String], inner: Fields[B]): ObjectField[A, B] =
    ObjectField(add(path, MappingNode(Vector.empty, Some(inner.mappingNodes))))

  @publicInBinary private[fields] def addNested[B](path: List[String], inner: Fields[B]): NestedField[A, B] =
    NestedField(add(path, MappingNode(Vector("type" -> RawJson.of("nested")), Some(inner.mappingNodes))))

  @publicInBinary private[fields] def addRaw[C](path: List[String], mapping: RawJson): RawField[A, C] =
    RawField(add(path, MappingNode(mapping.as[Map[String, RawJson]].toVector)))

  private def add(path: List[String], tpe: String, params: Vector[(String, RawJson)]): String = add(path, MappingNode.of(tpe, params))

  private def add(path: List[String], node: MappingNode): String =
    val rendered = path.mkString(".")
    registry.add(rendered, node)
    rendered

  private def requireScalar[V](path: List[String])(using codec: JsonCodec[V]): Unit =
    require(codec.fieldNames.isEmpty, s"'${path.mkString(".")}' is stored as an object; declare it with field.obj or field.nested")
end FieldDeclarations

final class VariantDeclarations[A] private[fields] (path: String, name: String, registry: MappingNode.Registry):
  def keyword: KeywordField[A, String] = keyword(identity)

  def keyword(configure: KeywordOptions => KeywordOptions): KeywordField[A, String] =
    registry.add(name, MappingNode.of("keyword", configure(MappingOptions.keyword).params))
    KeywordField(path)

  def text: TextField[A] = text(identity)

  def text(configure: TextOptions => TextOptions): TextField[A] =
    registry.add(name, MappingNode.of("text", configure(MappingOptions.text).params))
    TextField(path)
