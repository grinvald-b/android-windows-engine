public class Hello {
    static final String TEXT = "Hello World, \u05e9\u05dc\u05d5\u05dd";
    private int count;

    int loop(int n) {
        for (int i = 0; i < n; i++) {
            count += i % 3 == 0 ? i : -1;
        }
        return count;
    }

    public static void main(String[] args) {
        try {
            System.out.println(TEXT + new Hello().loop(args.length));
        } catch (RuntimeException e) {
            throw new IllegalStateException(e);
        }
    }
}
