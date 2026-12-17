package opensearch4s.fields

opaque type Distance = Double

object Distance:
  def meters(value: Double): Distance     = value
  def kilometers(value: Double): Distance = value * 1000
  def miles(value: Double): Distance      = value * 1609.344

  extension (distance: Distance)
    def toMeters: Double                       = distance
    private[opensearch4s] def rendered: String = s"${BigDecimal(distance).bigDecimal.stripTrailingZeros.toPlainString}m"
