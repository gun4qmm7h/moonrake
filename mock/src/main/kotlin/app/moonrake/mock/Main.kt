package app.moonrake.mock

import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * A stand-in printer to try the app against without risking a real one.
 *
 *   --lan           accept connections from the network (default: this machine only)
 *   --port N        default 7126, so it does not get confused with a real Moonraker on 7125
 *   --pace N        simulated seconds per real second, default 1
 *   --printing      start in the middle of a print
 *   --camera        provide a working webcam picture instead of a 502 error
 */
fun main(args: Array<String>) {
    fun value(name: String) = args.indexOf(name).takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }
    val lan = "--lan" in args
    val address = if (lan) lanAddress() ?: "127.0.0.1" else "127.0.0.1"
    MockMoonraker.HOST = address
    val printer = MockPrinter(pace = value("--pace")?.toDoubleOrNull() ?: 1.0)
    printer.tilt(0.0, -0.24, 0.12, 0.31)
    printer.give("bracket_v4.gcode", Slicer().slice(Slicer.bracket()))
    if ("--printing" in args) printer.printing("bracket_v4.gcode", 0.45)
    val mock = MockMoonraker(printer, lan)
    if ("--camera" in args) mock.camera = MockCamera.Working
    mock.start(value("--port")?.toIntOrNull() ?: 7126)
    println("Mock printer at $address:${mock.port}. Press Ctrl+C to stop.")
    Thread.currentThread().join()
}

private fun lanAddress(): String? = NetworkInterface.getNetworkInterfaces().asSequence()
    .filter { it.isUp && !it.isLoopback }.flatMap { it.inetAddresses.asSequence() }
    .filterIsInstance<Inet4Address>().firstOrNull { it.isSiteLocalAddress }?.hostAddress
