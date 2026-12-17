package opensearch4s.fields

@annotation.implicitNotFound("A vector is an Array[Float], a collection of Float, or an Option of either, not ${C}")
sealed trait VectorValue[C]

object VectorValue:
  private object Instance extends VectorValue[Any]

  given array: VectorValue[Array[Float]]                           = Instance.asInstanceOf[VectorValue[Array[Float]]]
  given collection: [C[x] <: Iterable[x]] => VectorValue[C[Float]] = Instance.asInstanceOf[VectorValue[C[Float]]]
  given option: [C] => VectorValue[C] => VectorValue[Option[C]]    = Instance.asInstanceOf[VectorValue[Option[C]]]
