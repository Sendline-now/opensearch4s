package opensearch4s.fields

@annotation.implicitNotFound(
  "field.text holds a String, not ${V}. Use field.keyword for ids and enums; a wrapper over a String takes `given TextType[Title] = TextType[String].as[Title]`"
)
sealed trait TextType[V]:
  def as[W]: TextType[W] = TextType.of

object TextType:
  inline def apply[V](using instance: TextType[V]): TextType[V] = instance

  private def of[V]: TextType[V] = new TextType[V] {}

  given string: TextType[String] = of
