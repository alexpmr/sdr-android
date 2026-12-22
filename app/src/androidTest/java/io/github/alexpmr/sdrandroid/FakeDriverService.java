package io.github.alexpmr.sdrandroid;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.util.Log;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.TimeUnit;

/** Servidor rtl_tcp com uma portadora AM fixa. Só fica livre quando recebe o comando de saída 0x7e. */
public class FakeDriverService extends Service {
    private static final int TRANSFER = 256 * 1024;
    static final long STATION = 145_430_000L;
    static volatile boolean busy;
    static volatile Runnable onListening;
    private volatile long center;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        int port = intent.getIntExtra("port", 0);
        int rate = intent.getIntExtra("rate", 0);
        center = intent.getLongExtra("center", 0);
        new Thread(() -> serve(port, rate), "fake-driver").start();
        return START_NOT_STICKY;
    }

    private void serve(int port, int rate) {
        try (ServerSocket server = new ServerSocket(port, 1, InetAddress.getByName("127.0.0.1"))) {
            onListening.run();
            try (Socket client = server.accept()) {
                DataOutputStream output = new DataOutputStream(client.getOutputStream());
                output.writeInt(0x52544c30);
                output.writeInt(5);
                output.writeInt(29);
                output.flush();
                new Thread(() -> stream(output, rate), "fake-iq").start();
                DataInputStream input = new DataInputStream(client.getInputStream());
                while (true) {
                    int command = input.readUnsignedByte();
                    int value = input.readInt();
                    if (command == 1) center = value;
                    if (command == 0x7e) {
                        busy = false;
                        return;
                    }
                }
            }
        } catch (Exception error) {
            // Sem o comando de saída o dongle continua "ocupado", e o próximo pedido falha.
            Log.w("FakeDriver", "Sessão encerrada sem despedida", error);
        }
    }

    private void stream(DataOutputStream output, int rate) {
        byte[] bytes = new byte[TRANSFER];
        double carrier = 0;
        double tone = 0;
        long next = System.nanoTime();
        try {
            while (true) {
                double step = 2 * Math.PI * (STATION - center) / rate;
                boolean audible = Math.abs(STATION - center) < rate / 2;
                for (int index = 0; index < TRANSFER; index += 2) {
                    double level = audible ? 38 * (1 + 0.6 * Math.sin(tone)) : 0;
                    bytes[index] = (byte) (int) (127.5 + level * Math.cos(carrier) + Math.random() * 4 - 2);
                    bytes[index + 1] = (byte) (int) (127.5 + level * Math.sin(carrier) + Math.random() * 4 - 2);
                    carrier = (carrier + step) % (2 * Math.PI);
                    tone = (tone + 2 * Math.PI * 1_000 / rate) % (2 * Math.PI);
                }
                next += TRANSFER / 2 * 1_000_000_000L / rate;
                long wait = next - System.nanoTime();
                if (wait > 0) TimeUnit.NANOSECONDS.sleep(wait);
                output.write(bytes);
            }
        } catch (Exception ignored) {
            // O cliente fechou a conexão.
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
