package opensearch4s.json

final class JsonCodecConfig private (
    val fieldNaming: FieldNaming,
    val discriminatorNaming: FieldNaming,
    val discriminatorField: String,
    val omitNoneFields: Boolean,
    val decodeMissingAsDefault: Boolean,
):
  require(discriminatorField.nonEmpty, "the discriminator field needs a name")

  def withFieldNaming(value: FieldNaming): JsonCodecConfig         = copy(fieldNaming = value)
  def withDiscriminatorNaming(value: FieldNaming): JsonCodecConfig = copy(discriminatorNaming = value)
  def withDiscriminatorField(name: String): JsonCodecConfig        = copy(discriminatorField = name)
  def withOmitNoneFields(value: Boolean): JsonCodecConfig          = copy(omitNoneFields = value)
  def withDecodeMissingAsDefault(value: Boolean): JsonCodecConfig  = copy(decodeMissingAsDefault = value)

  private def copy(
      fieldNaming: FieldNaming = fieldNaming,
      discriminatorNaming: FieldNaming = discriminatorNaming,
      discriminatorField: String = discriminatorField,
      omitNoneFields: Boolean = omitNoneFields,
      decodeMissingAsDefault: Boolean = decodeMissingAsDefault,
  ): JsonCodecConfig =
    new JsonCodecConfig(
      fieldNaming = fieldNaming,
      discriminatorNaming = discriminatorNaming,
      discriminatorField = discriminatorField,
      omitNoneFields = omitNoneFields,
      decodeMissingAsDefault = decodeMissingAsDefault,
    )

object JsonCodecConfig:
  val Default: JsonCodecConfig =
    new JsonCodecConfig(
      fieldNaming = FieldNaming.identity,
      discriminatorNaming = FieldNaming.identity,
      discriminatorField = "type",
      omitNoneFields = true,
      decodeMissingAsDefault = false,
    )

  val SnakeCase: JsonCodecConfig = Default.withFieldNaming(FieldNaming.snakeCase)

  given default: JsonCodecConfig = Default
