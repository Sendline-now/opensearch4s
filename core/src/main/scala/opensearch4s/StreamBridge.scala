package opensearch4s

@annotation.implicitNotFound(
  "No StreamBridge[${F}, ${S}]. A runtime module supplies it: import opensearch4s.runtime.cats.CatsInstances.given, opensearch4s.runtime.zio.ZioInstances.given, " +
    "opensearch4s.runtime.kyo.KyoInstances.given or opensearch4s.runtime.rapid.RapidInstances.given"
)
trait StreamBridge[F[*], S[*]]:
  def paged[R, A](acquire: F[R])(release: R => F[Unit])(next: R => F[Option[List[A]]])(using Streamable[S, A]): S[A]

  def foldChunks[A, B](elements: S[A], chunkSize: Int, initial: B)(step: (B, List[A]) => F[B])(using Streamable[S, A]): F[B]
