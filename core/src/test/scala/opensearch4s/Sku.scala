package opensearch4s

import opensearch4s.json.{JsonCodec, KeyCodec}

opaque type Sku = String

object Sku:
  def apply(value: String): Sku = value

  given JsonCodec[Sku] = JsonCodec[String].imap(apply)(identity)
  given KeyCodec[Sku]  = KeyCodec[String].imap(apply)(identity)
