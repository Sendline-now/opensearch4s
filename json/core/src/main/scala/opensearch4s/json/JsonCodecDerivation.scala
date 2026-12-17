package opensearch4s.json

import scala.deriving.Mirror

private[json] trait JsonCodecDerivation:
  inline def derived[A](using m: Mirror.Of[A], config: JsonCodecConfig): JsonCodec[A] =
    inline m match
      case p: Mirror.ProductOf[A] => ProductDerivation.derived[A](using p, config)
      case s: Mirror.SumOf[A]     => SumDerivation.derived[A](using s, config)
