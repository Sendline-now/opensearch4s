package opensearch4s

@annotation.implicitNotFound(
  "No Streamable[${S}, ${A}]. A runtime module supplies one for its own stream type — import that module's " +
    "givens (opensearch4s.runtime.cats.CatsInstances.given and so on). Some backends carry per-element evidence in it, so it " +
    "cannot be constructed from outside."
)
trait Streamable[S[*], A]

object Streamable:
  private[opensearch4s] def instance[S[*], A]: Streamable[S, A] = new Streamable[S, A] {}
