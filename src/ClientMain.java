import jade.core.Profile;
import jade.core.Runtime;
import jade.core.ProfileImpl;
import jade.wrapper.AgentContainer;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import java.io.FileReader;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.util.Enumeration;

public class ClientMain {
    public static void main(String[] args) {
        try {
            String mainHost = "10.103.255.16";
            if (args != null && args.length > 0 && args[0] != null && !args[0].trim().isEmpty()) mainHost = args[0].trim();

            String questionsPath = "src/questions.json";
            if (args != null && args.length > 1 && args[1] != null && !args[1].trim().isEmpty()) questionsPath = args[1].trim();

            String clientHost = null;
            if (args != null && args.length > 2 && args[2] != null && !args[2].trim().isEmpty()) {
                clientHost = args[2].trim();
            } else {
                clientHost = findFirstNonLoopbackIPv4();
                if (clientHost == null) clientHost = "127.0.0.1";
            }

            String clientPort = null;
            if (args != null && args.length > 3 && args[3] != null && !args[3].trim().isEmpty()) {
                clientPort = args[3].trim();
            } else {
                clientPort = String.valueOf(findFreePort());
            }

            System.out.println("[ClientMain] mainHost=" + mainHost + " clientHost=" + clientHost + " clientPort=" + clientPort);

            Runtime rt = Runtime.instance();
            Profile profile = new ProfileImpl();
            profile.setParameter(Profile.MAIN_HOST, mainHost);
            profile.setParameter(Profile.MAIN_PORT, "1099");
            profile.setParameter(Profile.LOCAL_HOST, clientHost);
            profile.setParameter(Profile.LOCAL_PORT, clientPort);

            AgentContainer client = null;
            try {
                client = rt.createAgentContainer(profile);
            } catch (Exception ex) {
                ex.printStackTrace();
            }

            if (client == null) {
                System.err.println("[ClientMain] ОШИБКА: не удалось создать контейнер клиента. Проверьте, что сервер " + mainHost + ":1099 доступен и что в клиентском брандмауэре открыт порт " + clientPort);
                return;
            }

            System.out.println("[ClientMain] Клиент успешно подключён к серверу");

            JSONParser parser = new JSONParser();
            JSONObject root = (JSONObject) parser.parse(new FileReader(questionsPath));
            JSONArray questions = (JSONArray) root.get("questions");

            for (Object obj : questions) {
                JSONObject q = (JSONObject) obj;
                long id = (long) q.get("id");
                client.createNewAgent("q_agent_" + id, "QuestionAgent", new Object[]{q.toJSONString()}).start();
            }

            System.out.println("[ClientMain] Все QuestionAgent'ы запущены");

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static String findFirstNonLoopbackIPv4() {
        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en.hasMoreElements()) {
                NetworkInterface nif = en.nextElement();
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
                Enumeration<InetAddress> addrEnum = nif.getInetAddresses();
                while (addrEnum.hasMoreElements()) {
                    InetAddress addr = addrEnum.nextElement();
                    if (addr.isLoopbackAddress()) continue;
                    String s = addr.getHostAddress();
                    if (s != null && !s.contains(":")) return s;
                }
            }
            String fallback = InetAddress.getLocalHost().getHostAddress();
            if (fallback != null) return fallback;
        } catch (Exception ignored) {}
        return null;
    }

    private static int findFreePort() {
        try (ServerSocket ss = new ServerSocket(0)) {
            return ss.getLocalPort();
        } catch (Exception e) {
            return 12000;
        }
    }
}
