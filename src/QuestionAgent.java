import jade.core.Agent;
import jade.domain.DFService;
import jade.domain.FIPAAgentManagement.DFAgentDescription;
import jade.domain.FIPAAgentManagement.ServiceDescription;
import jade.lang.acl.ACLMessage;
import jade.core.behaviours.CyclicBehaviour;
import org.json.simple.parser.JSONParser;
import org.json.simple.JSONObject;

public class QuestionAgent extends Agent {
    private String questionJson;
    private String section;
    private boolean assigned = false;

    @Override
    protected void setup() {
        System.out.println("[" + getLocalName() + "] запущен");

        try {
            DFAgentDescription dfd = new DFAgentDescription();
            dfd.setName(getAID());
            ServiceDescription sd = new ServiceDescription();
            sd.setType("question_agent");
            sd.setName(getLocalName());
            dfd.addServices(sd);
            DFService.register(this, dfd);
            System.out.println("[" + getLocalName() + "] зарегистрирован в DF");
        } catch (Exception e) {
            e.printStackTrace();
        }

        Object[] args = getArguments();
        if (args != null && args.length > 0) {
            questionJson = (String) args[0];
            try {
                JSONParser p = new JSONParser();
                JSONObject data = (JSONObject) p.parse(questionJson);
                section = (String) data.get("section");
            } catch (Exception e) {
                section = null;
            }
        }

        addBehaviour(new CyclicBehaviour() {
            @Override
            public void action() {
                ACLMessage msg = receive();
                if (msg != null) {
                    if (msg.getPerformative() == ACLMessage.REQUEST && !assigned) {
                        String content = msg.getContent();
                        boolean okToAssign = true;
                        if (content != null && content.startsWith("claim:not:")) {
                            String forbidden = content.substring("claim:not:".length());
                            if (section != null && section.equals(forbidden)) {
                                okToAssign = false;
                            }
                        }
                        if (okToAssign) {
                            ACLMessage reply = msg.createReply();
                            reply.setPerformative(ACLMessage.INFORM);
                            reply.setContent(questionJson);
                            send(reply);
                            assigned = true;
                            try { DFService.deregister(myAgent); } catch (Exception ignored) {}
                            System.out.println("[" + getLocalName() + "] назначен агенту " + msg.getSender().getLocalName());
                        } else {
                            ACLMessage reply = msg.createReply();
                            reply.setPerformative(ACLMessage.REFUSE);
                            reply.setContent("section_forbidden");
                            send(reply);
                        }
                    } else if (msg.getPerformative() == ACLMessage.REQUEST && assigned) {
                        ACLMessage reply = msg.createReply();
                        reply.setPerformative(ACLMessage.REFUSE);
                        reply.setContent("already_assigned");
                        send(reply);
                    }
                } else {
                    block();
                }
            }
        });
    }

    @Override
    protected void takeDown() {
        try { DFService.deregister(this); } catch (Exception ignored) {}
        System.out.println("[" + getLocalName() + "] завершил работу");
    }
}