import jade.core.Profile;
import jade.core.Runtime;
import jade.core.ProfileImpl;
import jade.wrapper.AgentContainer;
import jade.wrapper.AgentController;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import java.io.FileReader;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;

public class ServerMain {
    public static void main(String[] args) {
        try {
            String configPath = "src/server_config.json";
            if (args != null && args.length > 0 && args[0] != null && !args[0].trim().isEmpty()) configPath = args[0].trim();
            JSONParser parser = new JSONParser();
            JSONObject root = (JSONObject) parser.parse(new FileReader(configPath));
            int numTickets = ((Long) root.get("num_tickets")).intValue();

            String host = null;
            if (args != null && args.length > 1 && args[1] != null && !args[1].trim().isEmpty()) {
                host = args[1].trim();
            } else {
                host = findFirstNonLoopbackIPv4();
                if (host == null) host = "127.0.0.1";
            }

            Runtime rt = Runtime.instance();
            Profile profile = new ProfileImpl();
            profile.setParameter(Profile.MAIN, "true");
            profile.setParameter(Profile.GUI, "true");
            profile.setParameter(Profile.LOCAL_HOST, host);
            profile.setParameter(Profile.LOCAL_PORT, "1099");
            profile.setParameter("http.port", "7778");

            AgentContainer main = rt.createMainContainer(profile);

            TicketAgent.setExpectedTickets(numTickets);

            for (int i = 1; i <= numTickets; i++) {
                String name = "ticket_agent_" + i;
                AgentController ac = main.createNewAgent(name, "TicketAgent", new Object[]{String.valueOf(i)});
                ac.start();
                System.out.println("Создан агент билета: " + name);
            }

            System.out.println("=== СЕРВЕР ЗАПУЩЕН ===");
            System.out.println("MAIN_HOST=" + host + ", MAIN_PORT=1099");
            System.out.println("Будет сформировано " + numTickets + " билетов");
            System.out.println("Ожидаю клиентов с QuestionAgent'ами...\n");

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
            if (fallback != null && !fallback.startsWith("127.")) return fallback;
        } catch (Exception ignored) {}
        return null;
    }
}
