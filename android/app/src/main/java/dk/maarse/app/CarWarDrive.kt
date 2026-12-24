package dk.maarse.app

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Template

/** A car header with a back button and [title]. */
private fun header(title: String) = Header.Builder().setStartHeaderAction(Action.BACK).setTitle(title).build()

/** The warning before every trip: nothing is measured until Start. */
class CarWarDriveWarningScreen(carContext: CarContext, private val map: CarMapController) : Screen(carContext) {
    /** The warning text with Start and Cancel. */
    override fun onGetTemplate(): Template {
        val start = Action.Builder().setTitle(tr("Start")).setOnClickListener {
            val started = Mapping.start(carContext) == Mapping.Start.OK
            // A trip started here is seen here: the wardriving layer goes on.
            if (started) History.showCoverage = true
            toast(carContext, if (started) tr("Wardriving started") else tr("Wardriving could not start"))
            map.draw()
            screenManager.popToRoot()
        }.build()
        val cancel = Action.Builder().setTitle(tr("Cancel")).setOnClickListener { screenManager.pop() }.build()
        return MessageTemplate.Builder(tr(WarDrive.WARNING_CAR))
            .setHeader(header(tr("Wardriving"))).addAction(start).addAction(cancel).build()
    }
}

/** Shows a long toast on the car screen. */
private fun toast(context: CarContext, text: String) = CarToast.makeText(context, text, CarToast.LENGTH_LONG).show()
