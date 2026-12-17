package opensearch4s

@annotation.implicitNotFound(
  "No StreamBridge[${F}, ${S}]. A runtime module supplies it: import opensearch4s.cats.CatsInstances.given, opensearch4s.zio.ZioInstances.given, " +
    "opensearch4s.kyo.KyoInstances.given or opensearch4s.rapid.RapidInstances.given"
)
trait StreamBridge[F[*], S[*]]:
  def paged[R, A](acquire: F[R])(release: R => F[Unit])(next: R => F[Option[List[A]]])(using Streamable[S, A]): S[A]

  def foldChunks[A, B](elements: S[A], chunkSize: Int, initial: B)(step: (B, List[A]) => F[B])(using Streamable[S, A]): F[B]
