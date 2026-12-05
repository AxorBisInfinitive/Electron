package love.crysh.e;

public final class Main {
    private Main() {
    }

    public static void main(String[] args) {
        Sec3 sec = Sec3.of();
        Vec3 pos = Vec3.of(1, 1, 1);
        sec.set(pos, true);
        System.out.println(sec.get(pos));
    }
}
