import jade.core.AID;
import jade.core.Agent;
import jade.core.behaviours.TickerBehaviour;
import jade.domain.DFService;
import jade.domain.FIPAAgentManagement.DFAgentDescription;
import jade.domain.FIPAAgentManagement.ServiceDescription;
import jade.lang.acl.ACLMessage;
import jade.lang.acl.MessageTemplate;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;

import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.UUID;

public class TicketAgent extends Agent {

    private static final Map<Integer, TicketRecord> globalTickets = new ConcurrentHashMap<>();
    private static volatile int expectedTickets = -1;
    private static volatile boolean balancingCanStart = false;
    private static final AtomicInteger localBalancingFinishedCount = new AtomicInteger(0);
    private static final AtomicBoolean writerStarted = new AtomicBoolean(false);

    public static void setExpectedTickets(int n) {
        expectedTickets = n;
        System.out.println("[TicketAgent.registry] Ожидаемое число билетов: " + expectedTickets);
    }

    private static void submitTicketToRegistry(int ticketId, Question q1, Question q2) {
        TicketRecord r = new TicketRecord(ticketId, q1, q2);
        globalTickets.put(ticketId, r);
        System.out.println("[TicketAgent.registry] Получен билет " + ticketId + ": sum=" + r.getSum()
                + " (q" + q1.getId() + ":" + q1.getDifficulty() + ":" + q1.getSection()
                + " + q" + q2.getId() + ":" + q2.getDifficulty() + ":" + q2.getSection() + ")");

        if (expectedTickets > 0 && globalTickets.size() == expectedTickets) {
            balancingCanStart = true;
            System.out.println("[TicketAgent.registry] Все билеты собраны — распределённая балансировка может начаться");
        }
    }

    private static void printStatistics(List<TicketRecord> list) {
        int total = list.stream().mapToInt(TicketRecord::getSum).sum();
        double avg = list.stream().mapToInt(TicketRecord::getSum).average().orElse(0.0);
        int min = list.stream().mapToInt(TicketRecord::getSum).min().orElse(0);
        int max = list.stream().mapToInt(TicketRecord::getSum).max().orElse(0);
        int totalDev = list.stream().mapToInt(t -> Math.abs(t.getSum() - Math.round((float) total / list.size()))).sum();

        System.out.printf("Билетов: %d, total=%d, avg=%.2f, min=%d, max=%d, totalDeviation=%d\n",
                list.size(), total, avg, min, max, totalDev);

        for (TicketRecord t : list) {
            System.out.println("  ticket_" + t.ticketId + ": sum=" + t.getSum() +
                    " [" + t.q1.getId() + "(" + t.q1.getDifficulty() + ":" + t.q1.getSection() + "), " +
                    t.q2.getId() + "(" + t.q2.getDifficulty() + ":" + t.q2.getSection() + ")]");
        }
    }

    private static void writeUnifiedFileAtomic() throws Exception {
        List<TicketRecord> list = new ArrayList<>(globalTickets.values());
        list.sort(Comparator.comparingInt(t -> t.ticketId));

        System.out.println("\n=== СТАТИСТИКА: ПОСЛЕ РАСПРЕДЕЛЁННОЙ БАЛАНСИРОВКИ ===");
        printStatistics(list);

        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (TicketRecord t : list) {
            Map<String, Object> single = new LinkedHashMap<>();
            Map<String, Object> q1 = new LinkedHashMap<>();
            q1.put("id", t.q1.getId());
            q1.put("difficulty", t.q1.getDifficulty());
            q1.put("section", t.q1.getSection());
            Map<String, Object> q2 = new LinkedHashMap<>();
            q2.put("id", t.q2.getId());
            q2.put("difficulty", t.q2.getDifficulty());
            q2.put("section", t.q2.getSection());
            single.put("question_1", q1);
            single.put("question_2", q2);
            single.put("total_difficulty", t.getSum());
            out.put("ticket_" + t.ticketId, single);
        }

        StringBuilder sb = new StringBuilder();
        prettyPrintMap(out, sb, 0);

        try (RandomAccessFile raf = new RandomAccessFile("tickets.json", "rw");
             FileChannel channel = raf.getChannel();
             FileLock lock = channel.lock()) {

            raf.setLength(0);
            raf.write(sb.toString().getBytes("UTF-8"));
        }

        System.out.println("\n[TicketAgent.registry] unified tickets.json записан успешно (атомарно)");
    }

    private static void prettyPrintMap(Map<?, ?> map, StringBuilder sb, int indent) {
        sb.append("{\n");
        boolean first = true;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!first) sb.append(",\n");
            writeIndent(sb, indent + 2);
            sb.append("\"").append(entry.getKey()).append("\": ");
            Object v = entry.getValue();
            if (v instanceof Map) prettyPrintMap((Map<?, ?>) v, sb, indent + 2);
            else sb.append(v.toString());
            first = false;
        }
        sb.append("\n");
        writeIndent(sb, indent);
        sb.append("}");
    }

    private static void writeIndent(StringBuilder sb, int indent) {
        for (int i = 0; i < indent; i++) sb.append(" ");
    }

    private static class TicketRecord {
        final int ticketId;
        Question q1;
        Question q2;
        final Object lock = new Object();

        TicketRecord(int id, Question a, Question b) { ticketId = id; q1 = a; q2 = b; }
        int getSum() { return q1.getDifficulty() + q2.getDifficulty(); }
    }

    private static class SwapCandidate {
        final TicketRecord t1;
        final TicketRecord t2;
        final Question q1;
        final Question q2;
        final int deltaMax;
        final int deltaSum;
        SwapCandidate(TicketRecord t1, TicketRecord t2, Question q1, Question q2, int deltaMax, int deltaSum) {
            this.t1 = t1; this.t2 = t2; this.q1 = q1; this.q2 = q2; this.deltaMax = deltaMax; this.deltaSum = deltaSum;
        }
        boolean isBetterThan(SwapCandidate o) {
            if (this.deltaMax != o.deltaMax) return this.deltaMax > o.deltaMax;
            return this.deltaSum > o.deltaSum;
        }
    }

    private final List<Question> myQuestions = Collections.synchronizedList(new ArrayList<>());
    private int ticketId = 0;
    private volatile boolean finished = false;
    private final JSONParser parser = new JSONParser();
    private volatile boolean localBalancerStarted = false;
    private volatile boolean localBalancerFinished = false;

    // 👇 ЗАДЕРЖКА ПЕРЕД СБОРОМ ВОПРОСОВ
    private static final int STARTUP_DELAY_TICKS = 50; // ~16 секунд при 800 мс

    @Override
    protected void setup() {
        Object[] args = getArguments();
        if (args != null && args.length > 0) {
            try { ticketId = Integer.parseInt(args[0].toString()); } catch (Exception ignored) { ticketId = 0; }
        }

        System.out.println("[" + getLocalName() + "] Старт (ticketId=" + ticketId + ")");

        addBehaviour(new jade.core.behaviours.CyclicBehaviour() {
            @Override
            public void action() {
                ACLMessage msg = receive();
                if (msg != null) {
                    try {
                        int perf = msg.getPerformative();
                        String sender = msg.getSender().getLocalName();

                        if (perf == ACLMessage.INFORM && sender.startsWith("q_agent_")) {
                            JSONObject data = (JSONObject) parser.parse(msg.getContent());
                            long id = (long) data.get("id");
                            int diff = ((Long) data.get("difficulty")).intValue();
                            String sec = (String) data.get("section");
                            Question q = new Question(id, diff, sec);
                            boolean already = myQuestions.stream().anyMatch(x -> x.getId() == q.getId());
                            if (!already) {
                                myQuestions.add(q);
                                System.out.println("[" + getLocalName() + "] получил вопрос " + q);
                            }
                        } else if (perf == ACLMessage.PROPOSE && sender.startsWith("ticket_agent_")) {
                            handleIncomingProposal(msg);
                        } else if (perf == ACLMessage.INFORM && sender.startsWith("ticket_agent_")) {
                            System.out.println("[" + getLocalName() + "] получил уведомление о свапе от " + sender + ": " + msg.getContent());
                        }
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                } else {
                    block();
                }
            }
        });

        addBehaviour(new TickerBehaviour(this, 800) {
            private int tickCount = 0;
            private final long startTime = System.currentTimeMillis();
            private final long maxWaitMs = 60_000;
            private final Set<String> triedAgents = new HashSet<>();
            private final Random rnd = new Random();

            @Override
            protected void onTick() {
                tickCount++;

                // 👇 Ждём, пока не пройдёт задержка
                if (tickCount <= STARTUP_DELAY_TICKS) {
                    if (tickCount % 5 == 0) {
                        System.out.println("[" + getLocalName() + "] Инициализация... (" + tickCount + "/" + STARTUP_DELAY_TICKS + ")");
                    }
                    return;
                }

                if (finished) {
                    if (balancingCanStart && !localBalancerStarted) {
                        startLocalBalancer();
                    }
                    return;
                }

                if (myQuestions.size() >= 2) {
                    Question q1 = myQuestions.get(0);
                    Question q2 = myQuestions.get(1);
                    if (!q1.getSection().equals(q2.getSection())) {
                        submitTicketToRegistry(ticketId, q1, q2);
                        finished = true;
                        System.out.println("[" + getLocalName() + "] отправил билет в реестр и завершился (сбор вопросов)");
                        if (balancingCanStart && !localBalancerStarted) startLocalBalancer();
                        return;
                    } else {
                        myQuestions.remove(1);
                    }
                }

                if (System.currentTimeMillis() - startTime > maxWaitMs) {
                    System.err.println("[" + getLocalName() + "] НЕ удалось получить 2 вопроса за " + (maxWaitMs / 1000) + "s. Завершаю (без отправки).");
                    finished = true;
                    localBalancerFinished = true;
                    localBalancingFinishedCount.incrementAndGet();
                    checkAndWriteIfAllFinished();
                    return;
                }

                try {
                    ServiceDescription sd = new ServiceDescription();
                    sd.setType("question_agent");
                    DFAgentDescription template = new DFAgentDescription();
                    template.addServices(sd);
                    DFAgentDescription[] agents = DFService.search(myAgent, template);

                    List<DFAgentDescription> available = new ArrayList<>();
                    for (DFAgentDescription a : agents) {
                        String localName = a.getName().getLocalName();
                        if (!triedAgents.contains(localName)) available.add(a);
                    }

                    if (available.isEmpty()) {
                        if (tickCount % 5 == 0) {
                            System.out.println("[" + getLocalName() + "] нет новых QuestionAgent'ов для запроса (найдено " + agents.length + ")");
                        }
                        return;
                    }

                    DFAgentDescription chosen = available.get(rnd.nextInt(available.size()));
                    String chosenName = chosen.getName().getLocalName();

                    String content = "claim";
                    if (!myQuestions.isEmpty()) {
                        String forbidden = myQuestions.get(0).getSection();
                        content = "claim:not:" + forbidden;
                    }

                    ACLMessage req = new ACLMessage(ACLMessage.REQUEST);
                    req.addReceiver(chosen.getName());
                    req.setContent(content);
                    send(req);

                    triedAgents.add(chosenName);

                    if (tickCount % 5 == 0) {
                        System.out.println("[" + getLocalName() + "] отправил запрос " + content + " к " + chosenName);
                    }

                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        });
    }

    private void startLocalBalancer() {
        localBalancerStarted = true;
        new Thread(() -> {
            try {
                performLocalBalancing();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, getLocalName() + "-LocalBalancer").start();
    }

    private void performLocalBalancing() {
        if (!finished) {
            localBalancerFinished = true;
            int fin = localBalancingFinishedCount.incrementAndGet();
            checkAndWriteIfAllFinished();
            return;
        }

        int passes = 0;
        int maxPasses = 2000;
        boolean anyImprovement;

        do {
            anyImprovement = false;
            passes++;

            TicketRecord myRecord = globalTickets.get(ticketId);
            if (myRecord == null) break;

            int total = globalTickets.values().stream().mapToInt(TicketRecord::getSum).sum();
            int n = globalTickets.size();
            if (n == 0) break;
            int target = Math.round((float) total / n);

            for (TicketRecord other : globalTickets.values()) {
                if (other.ticketId == ticketId) continue;

                List<Question> myQs = Arrays.asList(myRecord.q1, myRecord.q2);
                List<Question> otherQs = Arrays.asList(other.q1, other.q2);

                SwapCandidate bestLocal = null;

                for (Question a : myQs) {
                    for (Question b : otherQs) {
                        Question myOther = (myRecord.q1.getId() == a.getId()) ? myRecord.q2 : myRecord.q1;
                        Question otherOther = (other.q1.getId() == b.getId()) ? other.q2 : other.q1;

                        if (myOther.getSection().equals(b.getSection())) continue;
                        if (otherOther.getSection().equals(a.getSection())) continue;

                        int curMaxDev = Math.max(Math.abs(myRecord.getSum() - target), Math.abs(other.getSum() - target));
                        int curTotalDev = Math.abs(myRecord.getSum() - target) + Math.abs(other.getSum() - target);

                        int newMySum = myRecord.getSum() - a.getDifficulty() + b.getDifficulty();
                        int newOtherSum = other.getSum() - b.getDifficulty() + a.getDifficulty();

                        int newMaxDev = Math.max(Math.abs(newMySum - target), Math.abs(newOtherSum - target));
                        int newTotalDev = Math.abs(newMySum - target) + Math.abs(newOtherSum - target);

                        int deltaMax = curMaxDev - newMaxDev;
                        int deltaSum = curTotalDev - newTotalDev;

                        if (deltaMax > 0 || (deltaMax == 0 && deltaSum > 0)) {
                            SwapCandidate cand = new SwapCandidate(myRecord, other, a, b, deltaMax, deltaSum);
                            if (bestLocal == null || cand.isBetterThan(bestLocal)) bestLocal = cand;
                        }
                    }
                }

                if (bestLocal != null) {
                    boolean swapped = proposeAndPerformSwap(bestLocal);
                    if (swapped) {
                        anyImprovement = true;
                        break;
                    }
                }
            }

        } while (anyImprovement && passes < maxPasses);

        localBalancerFinished = true;
        int finishedCount = localBalancingFinishedCount.incrementAndGet();
        System.out.println("[" + getLocalName() + "] локальная балансировка завершена (passes=" + passes + "). Всего завершивших: " + finishedCount + "/" + expectedTickets);

        checkAndWriteIfAllFinished();
    }

    private boolean proposeAndPerformSwap(SwapCandidate cand) {
        try {
            final TicketRecord t1 = cand.t1;
            final TicketRecord t2 = cand.t2;
            final Question a = cand.q1;
            final Question b = cand.q2;

            String partnerName = "ticket_agent_" + t2.ticketId;
            AID partnerAID = new AID(partnerName, AID.ISLOCALNAME);
            String convId = UUID.randomUUID().toString();

            JSONObject body = new JSONObject();
            body.put("proposerTicketId", t1.ticketId);
            body.put("proposerQuestionId", a.getId());
            body.put("proposerQuestionDifficulty", a.getDifficulty());
            body.put("proposerQuestionSection", a.getSection());
            body.put("otherTicketId", t2.ticketId);
            body.put("otherQuestionId", b.getId());
            body.put("otherQuestionDifficulty", b.getDifficulty());
            body.put("otherQuestionSection", b.getSection());
            body.put("targetTimestamp", System.currentTimeMillis());

            ACLMessage prop = new ACLMessage(ACLMessage.PROPOSE);
            prop.addReceiver(partnerAID);
            prop.setConversationId(convId);
            prop.setContent(body.toJSONString());
            send(prop);

            MessageTemplate mt = MessageTemplate.MatchConversationId(convId);
            ACLMessage reply = blockingReceive(mt, 3000);
            if (reply == null) return false;

            if (reply.getPerformative() == ACLMessage.REFUSE) return false;

            if (reply.getPerformative() == ACLMessage.ACCEPT_PROPOSAL) {
                TicketRecord firstLock = (t1.ticketId < t2.ticketId) ? t1 : t2;
                TicketRecord secondLock = (t1.ticketId < t2.ticketId) ? t2 : t1;

                synchronized (firstLock.lock) {
                    synchronized (secondLock.lock) {
                        boolean t1HasA = (t1.q1.getId() == a.getId()) || (t1.q2.getId() == a.getId());
                        boolean t2HasB = (t2.q1.getId() == b.getId()) || (t2.q2.getId() == b.getId());
                        if (!t1HasA || !t2HasB) {
                            ACLMessage fail = reply.createReply();
                            fail.setPerformative(ACLMessage.FAILURE);
                            fail.setConversationId(convId);
                            fail.setContent("precondition_changed");
                            send(fail);
                            return false;
                        }

                        Question myOther = (t1.q1.getId() == a.getId()) ? t1.q2 : t1.q1;
                        Question otherOther = (t2.q1.getId() == b.getId()) ? t2.q2 : t2.q1;
                        if (myOther.getSection().equals(b.getSection()) || otherOther.getSection().equals(a.getSection())) {
                            ACLMessage fail = reply.createReply();
                            fail.setPerformative(ACLMessage.FAILURE);
                            fail.setConversationId(convId);
                            fail.setContent("section_violation");
                            send(fail);
                            return false;
                        }

                        if (t1.q1.getId() == a.getId()) t1.q1 = b; else t1.q2 = b;
                        if (t2.q1.getId() == b.getId()) t2.q1 = a; else t2.q2 = a;

                        System.out.println("[" + getLocalName() + "] PerformedSwap: ticket_" + t1.ticketId + " <-> ticket_" + t2.ticketId +
                                " : q" + a.getId() + " <-> q" + b.getId() +
                                " -> sums: " + t1.getSum() + " , " + t2.getSum());

                        ACLMessage inform = new ACLMessage(ACLMessage.INFORM);
                        inform.addReceiver(partnerAID);
                        inform.setConversationId(convId);
                        JSONObject info = new JSONObject();
                        info.put("performedBy", getLocalName());
                        info.put("t1", t1.ticketId);
                        info.put("t2", t2.ticketId);
                        info.put("qFromT1", a.getId());
                        info.put("qFromT2", b.getId());
                        inform.setContent(info.toJSONString());
                        send(inform);
                        return true;
                    }
                }
            }

            return false;

        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    private void handleIncomingProposal(ACLMessage msg) {
        try {
            String convId = msg.getConversationId();
            JSONObject data = (JSONObject) parser.parse(msg.getContent());

            int proposerTicketId = ((Long) data.get("proposerTicketId")).intValue();
            long proposerQuestionId = (Long) data.get("proposerQuestionId");
            int otherTicketId = ((Long) data.get("otherTicketId")).intValue();
            long otherQuestionId = (Long) data.get("otherQuestionId");

            if (otherTicketId != ticketId) {
                ACLMessage refuse = msg.createReply();
                refuse.setPerformative(ACLMessage.REFUSE);
                refuse.setConversationId(convId);
                refuse.setContent("wrong_recipient");
                send(refuse);
                return;
            }

            TicketRecord myRecord = globalTickets.get(ticketId);
            TicketRecord proposerRecord = globalTickets.get(proposerTicketId);
            if (myRecord == null || proposerRecord == null) {
                ACLMessage refuse = msg.createReply();
                refuse.setPerformative(ACLMessage.REFUSE);
                refuse.setConversationId(convId);
                refuse.setContent("record_missing");
                send(refuse);
                return;
            }

            synchronized (myRecord.lock) {
                boolean iHaveB = (myRecord.q1.getId() == otherQuestionId) || (myRecord.q2.getId() == otherQuestionId);
                if (!iHaveB) {
                    ACLMessage refuse = msg.createReply();
                    refuse.setPerformative(ACLMessage.REFUSE);
                    refuse.setConversationId(convId);
                    refuse.setContent("i_dont_have_requested_question");
                    send(refuse);
                    return;
                }

                Question a = null;
                if (proposerRecord.q1.getId() == proposerQuestionId) a = proposerRecord.q1;
                else if (proposerRecord.q2.getId() == proposerQuestionId) a = proposerRecord.q2;

                Question b = null;
                if (myRecord.q1.getId() == otherQuestionId) b = myRecord.q1;
                else if (myRecord.q2.getId() == otherQuestionId) b = myRecord.q2;

                if (a == null || b == null) {
                    ACLMessage refuse = msg.createReply();
                    refuse.setPerformative(ACLMessage.REFUSE);
                    refuse.setConversationId(convId);
                    refuse.setContent("questions_not_found");
                    send(refuse);
                    return;
                }

                Question myOther = (myRecord.q1.getId() == b.getId()) ? myRecord.q2 : myRecord.q1;
                Question proposerOther = (proposerRecord.q1.getId() == a.getId()) ? proposerRecord.q2 : proposerRecord.q1;

                if (myOther.getSection().equals(a.getSection()) || proposerOther.getSection().equals(b.getSection())) {
                    ACLMessage refuse = msg.createReply();
                    refuse.setPerformative(ACLMessage.REFUSE);
                    refuse.setConversationId(convId);
                    refuse.setContent("section_violation");
                    send(refuse);
                    return;
                }

                int total = globalTickets.values().stream().mapToInt(TicketRecord::getSum).sum();
                int n = globalTickets.size();
                int target = (n == 0) ? myRecord.getSum() : Math.round((float) total / n);

                int mySum = myRecord.getSum();
                int proposerSum = proposerRecord.getSum();

                int curMaxDev = Math.max(Math.abs(mySum - target), Math.abs(proposerSum - target));
                int curTotalDev = Math.abs(mySum - target) + Math.abs(proposerSum - target);

                int newMySum = mySum - b.getDifficulty() + a.getDifficulty();
                int newProposerSum = proposerSum - a.getDifficulty() + b.getDifficulty();

                int newMaxDev = Math.max(Math.abs(newMySum - target), Math.abs(newProposerSum - target));
                int newTotalDev = Math.abs(newMySum - target) + Math.abs(newProposerSum - target);

                int deltaMax = curMaxDev - newMaxDev;
                int deltaSum = curTotalDev - newTotalDev;

                if (deltaMax > 0 || (deltaMax == 0 && deltaSum > 0)) {
                    ACLMessage accept = msg.createReply();
                    accept.setPerformative(ACLMessage.ACCEPT_PROPOSAL);
                    accept.setConversationId(convId);
                    accept.setContent("accepted");
                    send(accept);
                    return;
                } else {
                    ACLMessage refuse = msg.createReply();
                    refuse.setPerformative(ACLMessage.REFUSE);
                    refuse.setConversationId(convId);
                    refuse.setContent("not_improving");
                    send(refuse);
                    return;
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
            try {
                ACLMessage refuse = msg.createReply();
                refuse.setPerformative(ACLMessage.REFUSE);
                refuse.setContent("error");
                send(refuse);
            } catch (Exception ex) { ex.printStackTrace(); }
        }
    }

    private void checkAndWriteIfAllFinished() {
        if (expectedTickets <= 0) return;
        int finished = localBalancingFinishedCount.get();
        if (finished >= expectedTickets) {
            if (writerStarted.compareAndSet(false, true)) {
                try {
                    writeUnifiedFileAtomic();
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        }
    }
}