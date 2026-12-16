package com.tiguan.diag.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

fun hasBluetoothPermission(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }

fun bluetoothPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        emptyArray()
    }

@SuppressLint("MissingPermission")
fun pairedBluetoothDevices(context: Context): List<BluetoothDevice> {
    if (!hasBluetoothPermission(context)) return emptyList()
    val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return emptyList()
    val adapter = manager.adapter ?: return emptyList()
    return try {
        adapter.bondedDevices?.toList()?.sortedBy { deviceName(it) } ?: emptyList()
    } catch (_: SecurityException) {
        emptyList()
    }
}

@SuppressLint("MissingPermission")
fun bluetoothAdapterEnabled(context: Context): Boolean {
    if (!hasBluetoothPermission(context)) return false
    return try {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        manager?.adapter?.isEnabled ?: false
    } catch (_: SecurityException) {
        false
    }
}

@SuppressLint("MissingPermission")
fun deviceName(device: BluetoothDevice): String = try {
    device.name ?: device.address ?: "ELM327"
} catch (_: SecurityException) {
    "ELM327"
}

@SuppressLint("MissingPermission")
fun deviceAddress(device: BluetoothDevice): String = try {
    device.address ?: ""
} catch (_: SecurityException) {
    ""
}