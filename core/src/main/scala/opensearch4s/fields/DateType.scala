package opensearch4s.fields

import java.time.{Instant, LocalDate, LocalDateTime, OffsetDateTime, ZoneId}

@annotation.implicitNotFound(
  "${V} is not a date opensearch4s knows: use Instant, LocalDate, LocalDateTime or OffsetDateTime; a wrapper over one takes `given DateType[Day] = DateType[LocalDate].as(Day(_))`"
)
trait DateType[V]:
  def format: String
  def fromInstant(instant: Instant, zone: ZoneId): V

  def as[W](wrap: V => W): DateType[W] = DateType.of(format)((instant, zone) => wrap(fromInstant(instant, zone)))

object DateType:
  inline def apply[V](using instance: DateType[V]): DateType[V] = instance

  private val DateTime = "strict_date_optional_time_nanos||strict_date_optional_time||epoch_millis"

  def of[V](pattern: String)(read: (Instant, ZoneId) => V): DateType[V] =
    new DateType[V]:
      def format: String                                 = pattern
      def fromInstant(instant: Instant, zone: ZoneId): V = read(instant, zone)

  given instant: DateType[Instant]               = of(DateTime)((instant, _) => instant)
  given localDate: DateType[LocalDate]           = of("strict_date||epoch_millis")(_.atZone(_).toLocalDate)
  given localDateTime: DateType[LocalDateTime]   = of(DateTime)(_.atZone(_).toLocalDateTime)
  given offsetDateTime: DateType[OffsetDateTime] = of(DateTime)(_.atZone(_).toOffsetDateTime)
