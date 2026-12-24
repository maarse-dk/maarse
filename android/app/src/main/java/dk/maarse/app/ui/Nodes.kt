package dk.maarse.app.ui

import dk.maarse.app.Node
import dk.maarse.app.NodeEntry
import dk.maarse.app.Sensors

// The old Contacts tab lived here. People are found in Chats › Search and + New chat; repeaters have their home in
// You › Network › Repeaters (RepeatersUi.kt); sensors in You › Sensors.

/**
 * The people one can write to: Må:rse nodes that are not this device, a repeater or a sensor. Those with a nickname
 * come first, then those with a name, then the newest heard.
 */
fun peopleList(): List<NodeEntry> {
    val me = Node.me.value?.addr
    val sensorNodes = (Sensors.list.value ?: emptyList()).map { it.node }.toSet()
    return Node.nodes.value.values.filter { it.addr != me && it.addr !in sensorNodes && kindOf(it) != NodeKind.REPEATER }
        .sortedWith(compareByDescending<NodeEntry> { Node.nicknames.value.containsKey(it.addr) }.thenByDescending { !isUnnamed(Node.label(it.addr)) }.thenByDescending { it.lastHeard })
}
