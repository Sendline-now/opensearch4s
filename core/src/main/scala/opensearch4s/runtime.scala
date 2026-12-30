package opensearch4s

type Effect[F[*]]             = bridge4s.AsyncEffect[F]
type Streamable[S[*], A]      = bridge4s.streams.Streamable[S, A]
type StreamBridge[F[*], S[*]] = bridge4s.streams.StreamBridge[F, S]

object Effect:
  inline def apply[F[*]](using F: Effect[F]): F.type = F
