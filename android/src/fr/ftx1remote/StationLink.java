package fr.ftx1remote;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.SystemClock;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONException;
import org.json.JSONObject;

final class StationLink {
    interface Listener {
        void message(StationLink source, JSONObject message);
        void closed(StationLink source, String reason);
    }

    static final int RATE = 48000;
    static final int FRAME = 1920;
    private final String host;
    private final int port;
    private final String token;
    private final Listener listener;
    private final Socket socket = new Socket();
    private final ArrayBlockingQueue<JSONObject> commands = new ArrayBlockingQueue<>(8);
    private final ArrayBlockingQueue<byte[]> speaker = new ArrayBlockingQueue<>(5);
    private final Object wireLock = new Object();
    private final AtomicBoolean ended = new AtomicBoolean();
    private volatile long lastReply;
    private volatile boolean listening;
    private volatile boolean ready;
    private volatile Mic microphone;
    private DataOutputStream output;

    StationLink(String host, int port, String token, Listener listener) {
        this.host = host;
        this.port = port;
        this.token = token;
        this.listener = listener;
    }

    static JSONObject message(String type, Object... fields) {
        try {
            JSONObject message = new JSONObject().put("type", type);
            for (int i = 0; i < fields.length; i += 2) {
                message.put((String) fields[i], fields[i + 1]);
            }
            return message;
        } catch (JSONException exception) {
            throw new IllegalArgumentException(exception);
        }
    }

    void start() {
        new Thread(this::receive, "station-rx").start();
    }

    private void receive() {
        try {
            socket.connect(new InetSocketAddress(tailnetAddress(), port), 3500);
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(4300);
            output = new DataOutputStream(socket.getOutputStream());
            DataInputStream input = new DataInputStream(socket.getInputStream());
            sendJson(message("hello", "version", 1, "token", token));
            lastReply = SystemClock.elapsedRealtime();
            new Thread(this::monitor, "station-watch").start();
            while (!ended.get()) {
                int kind = input.readUnsignedByte();
                int length = input.readUnsignedShort();
                if (length < 1 || length > 4096) throw new IOException("Trame radio invalide.");
                byte[] payload = new byte[length];
                input.readFully(payload);
                lastReply = SystemClock.elapsedRealtime();
                if (kind == 1) {
                    JSONObject message = new JSONObject(new String(payload, StandardCharsets.UTF_8));
                    if ("hello".equals(message.optString("type")) && !ready) {
                        ready = true;
                        new Thread(this::sendCommands, "station-control").start();
                    }
                    if (!"pong".equals(message.optString("type"))) listener.message(this, message);
                } else if (kind == 2 && length == FRAME && listening && microphone == null) {
                    if (!speaker.offer(payload)) {
                        speaker.poll();
                        speaker.offer(payload);
                    }
                }
            }
        } catch (Exception exception) {
            close(ready ? "Connexion au serveur interrompue."
                : "Serveur inaccessible ou code refusé. Vérifie Tailscale et le code.");
        }
    }

    private InetAddress tailnetAddress() throws IOException {
        for (InetAddress address : InetAddress.getAllByName(host)) {
            byte[] ip = address.getAddress();
            if (ip.length == 4 && (address.isLoopbackAddress()
                    || (ip[0] == 100 && (ip[1] & 0xC0) == 64))) {
                return address;
            }
        }
        throw new IOException("Une adresse IPv4 Tailscale est nécessaire.");
    }

    private void monitor() {
        while (!ended.get()) {
            if (SystemClock.elapsedRealtime() - lastReply > 4700) {
                close("Le serveur ne répond plus.");
                return;
            }
            SystemClock.sleep(250);
        }
    }

    private void sendCommands() {
        long ping = 0;
        try {
            while (!ended.get()) {
                JSONObject command = commands.poll(250, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (command != null) sendJson(command);
                long now = SystemClock.elapsedRealtime();
                if (now >= ping) {
                    sendJson(message("ping"));
                    ping = now + 800;
                }
            }
        } catch (Exception exception) {
            close("Connexion au serveur interrompue.");
        }
    }

    private void sendJson(JSONObject json) throws IOException {
        synchronized (wireLock) {
            sendFrame(1, json.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private void sendFrame(int kind, byte[] payload) throws IOException {
        output.writeByte(kind);
        output.writeShort(payload.length);
        output.write(payload);
    }

    boolean command(JSONObject command) {
        return ready && !ended.get() && commands.offer(command);
    }

    boolean listen(boolean enable) {
        if (!command(message("listen", "enabled", enable))) return false;
        boolean start = enable && !listening;
        listening = enable;
        speaker.clear();
        if (start) {
            synchronized (this) {
                if (playback == null) {
                    playback = new Thread(this::play, "station-speaker");
                    playback.start();
                }
            }
        }
        return true;
    }

    private Thread playback;

    private void play() {
        AudioTrack track = null;
        try {
            int minimum = AudioTrack.getMinBufferSize(
                RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            AudioFormat format = new AudioFormat.Builder().setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build();
            track = new AudioTrack.Builder().setAudioFormat(format)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setBufferSizeInBytes(Math.max(FRAME * 3, minimum)).build();
            while (!ended.get()) {
                byte[] payload = speaker.poll(75, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (!listening || microphone != null) {
                    if (track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
                        track.pause();
                        track.flush();
                    }
                } else if (payload != null) {
                    if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) track.play();
                    if (track.write(payload, 0, payload.length, AudioTrack.WRITE_BLOCKING) < 0) {
                        throw new IOException("Lecture audio impossible.");
                    }
                }
            }
        } catch (Exception exception) {
            listening = false;
            command(message("listen", "enabled", false));
            listener.message(this, message("audio_error", "message", "Sortie audio Android indisponible."));
        } finally {
            if (track != null) track.release();
            synchronized (this) {
                playback = null;
            }
        }
    }

    synchronized boolean press() {
        if (!ready || ended.get() || microphone != null) return false;
        Mic request = new Mic();
        microphone = request;
        speaker.clear();
        new Thread(() -> record(request), "station-mic").start();
        return true;
    }

    void release() {
        Mic active = microphone;
        if (active != null) active.stop = true;
    }

    private static final class Mic {
        volatile boolean stop;
    }

    private void record(Mic request) {
        AudioRecord recorder = null;
        boolean armed = false;
        try {
            int minimum = AudioRecord.getMinBufferSize(
                RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            recorder = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,
                RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                Math.max(FRAME * 3, minimum));
            recorder.startRecording();
            if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IllegalStateException("Microphone indisponible");
            }
            byte[] frame = new byte[FRAME];
            int filled = 0;
            while (!request.stop && !ended.get()) {
                int bytes = recorder.read(frame, filled, FRAME - filled, AudioRecord.READ_BLOCKING);
                if (bytes <= 0) throw new IOException("Lecture du microphone interrompue.");
                filled += bytes;
                if (filled != FRAME) continue;
                synchronized (wireLock) {
                    if (request.stop || ended.get()) break;
                    if (!armed) {
                        sendJson(message("ptt", "pressed", true));
                        armed = true;
                    }
                    sendFrame(2, frame);
                }
                filled = 0;
            }
        } catch (Exception exception) {
            listener.message(this, message("tx_error", "message", "Microphone ou liaison TX indisponible."));
        } finally {
            if (armed && !ended.get()) {
                try {
                    sendJson(message("ptt", "pressed", false));
                } catch (IOException exception) {
                    close("Connexion interrompue pendant le PTT.");
                }
            }
            if (recorder != null) recorder.release();
            microphone = null;
            listener.message(this, message("mic_stopped"));
        }
    }

    void close(String reason) {
        if (!ended.compareAndSet(false, true)) return;
        release();
        try {
            socket.close();
        } catch (IOException ignored) {
            // The server also releases PTT on timeout or socket closure.
        }
        listener.closed(this, reason);
    }
}
