package dk.maarse.app

/**
 * Which camera the drawing on top of the map (pins, cells, the route) is placed with.
 *
 * The map library draws on its own thread, and its picture reaches the screen one or more frames after the camera
 * was asked to move; on a slow phone a zoom can stall for three or four frames. Placing the pins with the asked
 * camera makes them run ahead of the roads and "swim" (measured on a Samsung A71: up to 60 px). So a camera that is
 * only asked for is kept here, and the drawing takes it over when the map has finished a frame, or has settled.
 */
class CameraFollow<T : Any> {
    private var asked: T? = null

    /** The camera to draw with; null until the map has shown a first frame. */
    var shown: T? = null
        private set

    /** The camera moved, by a gesture, an animation or a call. Nothing is redrawn yet. */
    fun ask(camera: T) { asked = camera }

    /** The map finished drawing a frame: the drawing on top catches up with what was asked for. */
    fun frameFinished(): T? { shown = asked ?: shown; return shown }

    /** The camera stopped: the last asked camera is the final one. */
    fun settled(camera: T): T { asked = camera; shown = camera; return camera }
}
