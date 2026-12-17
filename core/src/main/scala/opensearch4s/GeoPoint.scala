package opensearch4s

import opensearch4s.json.JsonCodec

final case class GeoPoint(lat: Double, lon: Double) derives JsonCodec
