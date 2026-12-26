package io.github.springstudent.desktop.robots;

import io.github.springstudent.dekstop.common.log.Log;
import io.github.springstudent.dekstop.common.remote.bean.RobotCaptureResponse;
import io.github.springstudent.dekstop.common.remote.bean.RobotCaputureReq;
import io.github.springstudent.dekstop.common.remote.bean.RobotKeyControl;
import io.github.springstudent.dekstop.common.remote.bean.RobotMouseControl;
import io.github.springstudent.dekstop.common.remote.bean.RobotSasControl;

import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Properties;

/**
 * @author ZhouNing
 * @date 2025/9/30 8:40
 **/
public class RobotsServer {
    private volatile boolean running;

    private final int port;

    private ServerSocket serverSocket;

    private RobotsHandler remoteRobots;

    private static char osId = System.getProperty("os.name").toLowerCase().charAt(0);

    public RobotsServer(int port) {
        this.port = port;
        this.remoteRobots = new RobotsHandler();
    }

    /**
     * 开启服务
     */
    public void start() {
        running = true;
        try {
            this.serverSocket = new ServerSocket(port);
            Log.info("Robots Server started on port " + port);
            while (running) {
                try {
                    Socket socket = serverSocket.accept();
                    Log.info("Client connected");
                    new Thread(() -> handleClient(socket)).start();
                } catch (IOException e) {
                    if (running) {
                        Log.error("Error accepting client", e);
                    } else {
                        Log.info("Server stopped accepting connections.");
                    }
                }
            }
        } catch (IOException e) {
            Log.error("Failed to start Robots Server", e);
        } finally {
            stop();
        }
    }

    private void handleClient(Socket socket) {
        try (Socket client = socket; ObjectOutputStream out = new ObjectOutputStream(client.getOutputStream()); ObjectInputStream in = new ObjectInputStream(client.getInputStream())) {
            while (running) {
                Object obj = in.readObject();
                if (obj != null) {
                    if (obj instanceof RobotMouseControl) {
                        remoteRobots.handleMouseControl((RobotMouseControl) obj);
                    } else if (obj instanceof RobotKeyControl) {
                        remoteRobots.handleKeyControl((RobotKeyControl) obj);
                    } else if (obj instanceof RobotSasControl) {
                        int result = remoteRobots.sendSas();
                        if (result == 1) {
                            Log.info("SendSAS invoked");
                        } else {
                            Log.warn("SendSAS failed, code=" + result);
                        }
                    } else if (obj instanceof RobotCaputureReq) {
                        // 每次截图使用新线程：新线程尚未在旧桌面留下 GDI/消息资源，切到 Winlogon 安全桌面最稳
                        new Thread(() -> {
                            try {
                                byte[] screenBytes = remoteRobots.captureScreen();
                                if (screenBytes == null) {
                                    Log.warn("captureScreen returned null");
                                }
                                RobotCaptureResponse response = new RobotCaptureResponse(screenBytes, ((RobotCaputureReq) obj).getId());
                                synchronized (out) {
                                    out.writeObject(response);
                                    out.flush();
                                    out.reset();
                                }
                            } catch (Exception e) {
                                e.printStackTrace();
                            }
                        }).start();
                    }
                }
            }
        } catch (EOFException eof) {
            Log.info("Client disconnected: " + socket.getInetAddress());
        } catch (Exception e) {
            Log.error("Error handling client: " + socket.getInetAddress(), e);
        }
    }

    /**
     * 停止服务
     */
    public void stop() {
        running = false;
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException e) {
            Log.error("Error closing server socket", e);
        }
        Log.info("Robots Server stopped.");
    }

    public static char getOsId() {
        return osId;
    }

    public static void main(String[] args) {
        int robotPort = 55678;
        if (System.getProperty("robotPort") != null) {
            robotPort = Integer.parseInt(System.getProperty("robotPort"));
        }
        if (System.getProperty("configFile") != null) {
            Properties properties = new Properties();
            try (InputStream input = new FileInputStream(System.getProperty("configFile"))) {
                properties.load(input);
                if (properties.getProperty("robotPort") != null) {
                    robotPort = Integer.parseInt(properties.getProperty("robotPort"));
                }
            } catch (Exception e) {
                Log.warn("Load config file error!", e);
            }
        }
        RobotsServer server = new RobotsServer(robotPort);
        server.start();
    }
}
