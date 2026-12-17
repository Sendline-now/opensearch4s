package opensearch4s.fields

@annotation.implicitNotFound("Cannot tell what a single value of ${C} is, so it cannot be an OpenSearch field")
sealed trait ScalarOf[C, V]

sealed trait WholeValue:
  given whole: [A] => ScalarOf[A, A] = ScalarOf.Instance.asInstanceOf[ScalarOf[A, A]]

object ScalarOf extends WholeValue:
  private[fields] object Instance extends ScalarOf[Any, Any]

  given option: [A, V] => ScalarOf[A, V] => ScalarOf[Option[A], V] = Instance.asInstanceOf[ScalarOf[Option[A], V]]

  given collection: [C[x] <: Iterable[x], A, V] => ScalarOf[A, V] => ScalarOf[C[A], V] = Instance.asInstanceOf[ScalarOf[C[A], V]]
