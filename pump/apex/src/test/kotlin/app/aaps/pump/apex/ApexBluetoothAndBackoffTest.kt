package app.aaps.pump.apex

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.apex.connectivity.ApexBluetooth
import app.aaps.pump.apex.utils.keys.ApexStringKey
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.UUID

class ApexBluetoothAndBackoffTest {

    private val aapsLogger: AAPSLogger = mock()
    private val context: Context = mock()
    private val bluetoothManager: BluetoothManager = mock()
    private val bluetoothAdapter: BluetoothAdapter = mock()
    private val preferences: Preferences = mock()
    private val notificationManager: NotificationManager = mock()
    private val apexDriverStatus: ApexDriverStatus = mock()
    private val gatt: BluetoothGatt = mock()

    private lateinit var apexBluetooth: ApexBluetooth

    companion object {
        private val readServiceUuid = UUID.fromString("0000FFE0-0000-1000-8000-00805F9B34FB")
        private val writeServiceUuid = UUID.fromString("0000FFE5-0000-1000-8000-00805F9B34FB")
        private val readCharUuid = UUID.fromString("0000FFE4-0000-1000-8000-00805F9B34FB")
        private val writeCharUuid = UUID.fromString("0000FFE9-0000-1000-8000-00805F9B34FB")
        private val cccUuid = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

        private lateinit var parcelUuidMock: MockedStatic<ParcelUuid>

        @BeforeAll
        @JvmStatic
        fun initAndroidMocks() {
            parcelUuidMock = Mockito.mockStatic(ParcelUuid::class.java)
            parcelUuidMock.`when`<ParcelUuid> { ParcelUuid.fromString(any()) }.thenAnswer { inv ->
                val raw = inv.getArgument<String>(0)
                val uuid = UUID.fromString(raw)
                mock<ParcelUuid>().also { whenever(it.uuid).thenReturn(uuid) }
            }
        }

        @AfterAll
        @JvmStatic
        fun closeAndroidMocks() {
            parcelUuidMock.close()
        }
    }

    @BeforeEach
    fun setUp() {
        whenever(context.getSystemService(BluetoothManager::class.java)).thenReturn(bluetoothManager)
        whenever(bluetoothManager.adapter).thenReturn(bluetoothAdapter)
        whenever(preferences.get(ApexStringKey.SerialNumber)).thenReturn("34310294")
        whenever(preferences.get(ApexStringKey.BluetoothAddress)).thenReturn("")

        Mockito.mockConstruction(ScanFilter.Builder::class.java) { builder, _ ->
            whenever(builder.setDeviceName(any())).thenReturn(builder)
            whenever(builder.setServiceUuid(any())).thenReturn(builder)
            whenever(builder.build()).thenReturn(mock())
        }.use {
            Mockito.mockConstruction(ScanSettings.Builder::class.java) { builder, _ ->
                whenever(builder.setScanMode(any())).thenReturn(builder)
                whenever(builder.build()).thenReturn(mock())
            }.use {
                apexBluetooth = ApexBluetooth(
                    aapsLogger = aapsLogger,
                    preferences = preferences,
                    context = context,
                    notificationManager = notificationManager,
                    apexDriverStatus = apexDriverStatus
                )
            }
        }
    }

    @Test
    fun earlyOnMtuChangedBeforeDiscoveryIsIgnoredWithoutDisconnectOrError() {
        assertThat(apexBluetooth.servicesDiscovered).isFalse()

        apexBluetooth.gattCallback.onMtuChanged(gatt, 251, BluetoothGatt.GATT_SUCCESS)

        verify(gatt, never()).disconnect()
        verify(gatt, never()).setCharacteristicNotification(any(), any())
        verify(apexDriverStatus, never()).updateConnectionState(ApexDriverStatus.ConnectionState.Disconnecting)
    }

    @Test
    fun onServicesDiscoveredSetsFlagAndSubsequentOnMtuChangedRequestsNotifications() {
        val readService: BluetoothGattService = mock()
        val writeService: BluetoothGattService = mock()
        val readChar: BluetoothGattCharacteristic = mock()
        val writeChar: BluetoothGattCharacteristic = mock()
        val cccDescriptor: BluetoothGattDescriptor = mock()

        whenever(gatt.getService(readServiceUuid)).thenReturn(readService)
        whenever(gatt.getService(writeServiceUuid)).thenReturn(writeService)
        whenever(readService.getCharacteristic(readCharUuid)).thenReturn(readChar)
        whenever(writeService.getCharacteristic(writeCharUuid)).thenReturn(writeChar)
        whenever(readChar.getDescriptor(cccUuid)).thenReturn(cccDescriptor)

        apexBluetooth.gattCallback.onServicesDiscovered(gatt, BluetoothGatt.GATT_SUCCESS)

        assertThat(apexBluetooth.servicesDiscovered).isTrue()
        verify(gatt).requestMtu(512)

        apexBluetooth.gattCallback.onMtuChanged(gatt, 251, BluetoothGatt.GATT_SUCCESS)

        verify(gatt).setCharacteristicNotification(eq(readChar), eq(true))
    }

    @Test
    fun disconnectResetsServicesDiscoveredFlag() {
        val readService: BluetoothGattService = mock()
        val writeService: BluetoothGattService = mock()
        whenever(gatt.getService(readServiceUuid)).thenReturn(readService)
        whenever(gatt.getService(writeServiceUuid)).thenReturn(writeService)

        apexBluetooth.gattCallback.onServicesDiscovered(gatt, BluetoothGatt.GATT_SUCCESS)
        assertThat(apexBluetooth.servicesDiscovered).isTrue()

        apexBluetooth.gattCallback.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothGatt.STATE_DISCONNECTED)

        assertThat(apexBluetooth.servicesDiscovered).isFalse()
    }

    @Test
    fun reconnectBackoffFollowsExponentialScheduleCappedAt15Seconds() {
        val service = ApexService()

        assertThat(service.reconnectBackoffDelayMs(0)).isEqualTo(1_000L)
        assertThat(service.reconnectBackoffDelayMs(1)).isEqualTo(2_000L)
        assertThat(service.reconnectBackoffDelayMs(2)).isEqualTo(4_000L)
        assertThat(service.reconnectBackoffDelayMs(3)).isEqualTo(8_000L)
        assertThat(service.reconnectBackoffDelayMs(4)).isEqualTo(15_000L)
        assertThat(service.reconnectBackoffDelayMs(10)).isEqualTo(15_000L)
    }

    @Test
    fun wakeReconnectLoopCompletesWithoutError() {
        val service = ApexService()
        service.wakeReconnectLoop()
        assertThat(service.reconnectBackoffDelayMs(0)).isEqualTo(1_000L)
    }
}
