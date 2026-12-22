package io.github.alexpmr.sdrandroid;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * Responde ao intent iqsrc:// como o SDR driver. Escrito em Java porque o processo do APK de teste
 * não recebe a biblioteca padrão do Kotlin, que fica só no APK do app.
 */
public class FakeDriverActivity extends Activity {
    /** Centro que simula a ausência de dongle: 446,000 MHz menos o deslocamento de 15 kHz. */
    static final long NO_DONGLE_CENTER = 445_985_000L;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String[] arguments = getIntent().getData().toString().replace("iqsrc://", "").split(" ");
        long center = Long.parseLong(argument(arguments, "-f"));
        if (center == NO_DONGLE_CENTER) {
            fail(3, "No compatible devices found");
        } else if (FakeDriverService.busy) {
            fail(-6, "LIBUSB_ERROR_BUSY");
        } else {
            FakeDriverService.busy = true;
            FakeDriverService.onListening = () -> runOnUiThread(() -> {
                setResult(RESULT_OK, new Intent()
                    .putExtra("supportedTcpCommands", new int[] {1, 2, 3, 0x7e})
                    .putExtra("deviceName", "rtl-sdr /dev/bus/usb/001/002"));
                finish();
            });
            startService(new Intent(this, FakeDriverService.class)
                .putExtra("port", Integer.parseInt(argument(arguments, "-p")))
                .putExtra("rate", Integer.parseInt(argument(arguments, "-s")))
                .putExtra("center", center));
        }
    }

    private void fail(int code, String message) {
        setResult(RESULT_CANCELED, new Intent()
            .putExtra("detailed_exception_code", code)
            .putExtra("detailed_exception_message", message));
        finish();
    }

    private static String argument(String[] arguments, String name) {
        for (int index = 0; index + 1 < arguments.length; index += 2) {
            if (arguments[index].equals(name)) return arguments[index + 1];
        }
        throw new IllegalArgumentException(name);
    }
}
