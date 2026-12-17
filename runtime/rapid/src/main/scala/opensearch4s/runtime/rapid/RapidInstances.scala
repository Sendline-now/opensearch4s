package opensearch4s.runtime.rapid

trait RapidInstances extends TaskToEffectInstance, TaskToBridgeInstance

object RapidInstances extends RapidInstances
