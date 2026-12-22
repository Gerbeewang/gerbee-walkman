package com.yearring.music;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.function.Function;

/** Small HTTP fixture that uses only APIs available to Android's unit-test compiler. */
final class LoopbackSubsonicServer implements AutoCloseable {
    private final ServerSocket server;
    private final Thread worker;
    private volatile Throwable failure;

    LoopbackSubsonicServer(Function<String, String> respond) throws IOException {
        server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        worker = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket socket = server.accept()) {
                    socket.setSoTimeout(5000);
                    BufferedReader input = new BufferedReader(new InputStreamReader(
                            socket.getInputStream(), StandardCharsets.US_ASCII));
                    String line = input.readLine();
                    if (line == null) continue;
                    String uri = line.split(" ", 3)[1];
                    int contentLength = 0;
                    while ((line = input.readLine()) != null && !line.isEmpty()) {
                        if (line.regionMatches(true, 0, "Content-Length:", 0, 15)) {
                            contentLength = Integer.parseInt(line.substring(15).trim());
                        }
                    }
                    int remaining = contentLength;
                    while (remaining > 0) {
                        int skipped = input.read();
                        if (skipped < 0) break;
                        remaining--;
                    }
                    byte[] body = respond.apply(uri).getBytes(StandardCharsets.UTF_8);
                    OutputStream output = socket.getOutputStream();
                    output.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\n"
                            + "Connection: close\r\nContent-Length: " + body.length + "\r\n\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
                    output.write(body);
                    output.flush();
                } catch (Throwable error) {
                    if (!server.isClosed()) failure = error;
                }
            }
        }, "gerbee-loopback-fixture");
        worker.setDaemon(true);
        worker.start();
    }

    int port() { return server.getLocalPort(); }

    @Override public void close() {
        try { server.close(); worker.join(5000); }
        catch (IOException error) { throw new AssertionError(error); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new AssertionError(error); }
        if (worker.isAlive()) throw new AssertionError("HTTP fixture did not stop");
        if (failure != null) throw new AssertionError("HTTP fixture failed", failure);
    }
}
