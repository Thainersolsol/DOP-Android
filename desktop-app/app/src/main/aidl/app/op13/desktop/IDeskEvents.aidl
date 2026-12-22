package app.op13.desktop;
interface IDeskEvents {
    oneway void shortcut(String name);
    oneway void pointer(boolean down, float x, float y); // a mouse button or finger went down or up on the desktop
    oneway void cursor(float x, float y);
    oneway void edge(int zone); // the pointer reached a screen edge with the button held: 0 none, else a snap area
    oneway void rest(float x, float y); // the pointer has stopped
    oneway void recorded(int combo); // the keys pressed while recording a shortcut
    oneway void inputs(in List<String> names); // mice and keyboards now read directly
}
