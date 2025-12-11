public class Question {
    private final long id;
    private final int difficulty;  // 1–5
    private final String section;  // раздел / секция

    public Question(long id, int difficulty, String section) {
        this.id = id;
        this.difficulty = difficulty;
        this.section = section;
    }

    public long getId() { return id; }
    public int getDifficulty() { return difficulty; }
    public String getSection() { return section; }

    @Override
    public String toString() {
        return "Question{id=" + id + ", difficulty=" + difficulty + ", section='" + section + "'}";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        Question question = (Question) o;
        return id == question.id;
    }

    @Override
    public int hashCode() {
        return Long.valueOf(id).hashCode();
    }
}
