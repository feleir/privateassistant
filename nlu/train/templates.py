"""Sentence templates per intent, in the grammar of grammar.py.

Each entry is (weight, template). Intents that refer to the previous command ("turn it off",
"a bit brighter") are the same intents as the explicit ones, just without a [T] slot: the
assistant fills the target from its conversation context, or hands the sentence to the language
model when there is none.

To add an intent: add its templates here (or as eval templates, see generate.py), add its row to
nlu/assets/nlu/en/intents.json, and run nlu/train.sh.
"""

ON = "(turn|switch|put|power|flip|click|get) on"
OFF = "(turn|switch|put|power|shut|flip|click|knock) off"
PLS = "(please|for me|thanks|thank you|now|right now|if you can|cheers|)"
IT = "(it|them|those|that|these|they|this|this one|that one|the same|)"

INTENTS = {
    "lights_on": [
        (5, "<PRE> " + ON + " (the |)[CROOM] " + PLS),
        (2, "<PRE> (turn|switch) (the |)[CROOM] on " + PLS),
        (6, "<PRE> " + ON + " (the |my |our |)[T] " + PLS),
        (6, "<PRE> (turn|switch|put|flip|power) (the |my |our |)[T] on " + PLS),
        # A scene's name said like a light: the intent table activates the scene.
        (2, "<PRE> (turn|switch|put) on (the |)[ST] " + PLS),
        (3, "(the |)[T] on " + PLS),
        (2, "<PRE> [LIGHTS] on in the [ROOM] " + PLS),
        (1, "<PRE> can (we|i) (have|get) (the |)[T] on " + PLS),
        (1, "i(d| would) like the [T] on " + PLS),
        (1, "<PRE> light up the [T]"),
        (1, "<PRE> (turn|switch) on (the |)[LIGHTS] in the [ROOM]"),
        (1, "<PRE> (turn|switch) on (all|every) (the |)[T]"),
        (1, "i can(t|not) see (anything |a thing |)in the [ROOM]"),
        # Follow-ups: no target, the previous one is meant.
        (4, "<PRE> (turn|switch|put) " + IT + " (back |)on (again|) " + PLS),
        (2, "<PRE> (turn|switch) (back |)on " + IT + " (again|)"),
        (2, "(and |)(back |)on (again|)"),
        (1, "<NEG> (turn|switch) (on|off) the <TW>(,|) (turn|switch) on the [T] (instead|)"),
    ],
    "lights_off": [
        (8, "<PRE> " + OFF + " (the |)[CROOM] " + PLS),
        (3, "<PRE> (turn|switch) (the |)[CROOM] off " + PLS),
        (2, "<PRE> (turn|switch) [ALLT] off " + PLS),
        (6, "<PRE> " + OFF + " (the |my |our |)[T] " + PLS),
        (6, "<PRE> (turn|switch|put|shut|flip|power) (the |my |our |)[T] off " + PLS),
        (3, "(the |)[T] off " + PLS),
        (1, "[T] out"),
        (1, "<PRE> kill the [T] " + PLS),
        (1, "<PRE> cut the [T]"),
        (1, "[LIGHTS] out (in the [ROOM]|)"),
        (1, "<PRE> [LIGHTS] off in the [ROOM] " + PLS),
        (1, "<PRE> (turn|switch) off (all|every) (the |)[T]"),
        (1, "we do(nt|n't| not) need the [T] (anymore|any more|now|on)"),
        (1, "no(body| one) is in the [ROOM] (anymore|now|)"),
        (1, "the [ROOM] is empty (now|) (turn the lights off|)"),
        (1, "<PRE> (turn|switch) everything off in the [ROOM]"),
        (1, "(im|i am|we are|were) (going to bed|off to bed|leaving|going out|heading out)(,|) (so |)(switch|turn) [T] off"),
        (4, "<PRE> (turn|switch|put|shut) " + IT + " (back |)off (again|) " + PLS),
        (2, "<PRE> (turn|switch|shut) off " + IT + " (again|)"),
        (2, "(and |)(back |)off (again|)"),
        (1, "(actually |no |)(turn|switch) " + IT + " off (again|)"),
        # A negation followed by the request itself is a request.
        (1, "<NEG> (turn|switch) (off|on) the <TW>(,|) (turn|switch) off the [T] (instead|)"),
    ],
    "lights_toggle": [
        (5, "<PRE> toggle (the |)[T] " + PLS),
        (2, "<PRE> flip the [T] " + PLS),
        (1, "<PRE> (switch|flick) the [T] (over|around)"),
        (1, "toggle (it|them|the lights|)"),
    ],
    "lights_set_brightness": [
        (1, "<PRE> (set|put|dim) the [CROOM] (to|at) [L]"),
        (6, "<PRE> (set|put|turn|make|dim|change|bring|adjust|take) (the |)[T] (to|at|on) [L] " + PLS),
        (3, "<PRE> (set|put|change) (the |)(brightness of the |)[T] (brightness |)(to|at) [L] " + PLS),
        (3, "(the |)[T] (to|at) [L] " + PLS),
        (2, "<PRE> brightness (to |at |)[L] (in the [ROOM]|for the [T]|)"),
        (2, "<PRE> (set|put) the brightness (in the [ROOM] |of the [T] |)to [L]"),
        (2, "<PRE> (dim|bring) (the |)[T] (down |)to [L]"),
        (1, "<PRE> (bring|turn) (the |)[T] up to [L]"),
        (1, "<PRE> make (the |)[T] [L] (brightness|percent|)"),
        (1, "<PRE> (turn|switch) on the [T] (and set it to|at|to) [L]"),
        (1, "<PRE> (switch|turn) the [T] on (and set it to|at) [L]"),
        (1, "(the |)[T] should be (about |around |)[L]"),
        (1, "<PRE> (make|set|put) the [T] as bright as (it goes|possible|it can go)"),
        (3, "<PRE> (set|put|make|turn|bring|dim) " + IT + " (to|at|down to|up to) [L] " + PLS),
        (1, "(make it|put it at|at|to) [L]"),
    ],
    "lights_brighter": [
        (1, "<PRE> (brighten|turn up) the [CROOM] ([M]|)"),
        (5, "<PRE> (brighten|brighten up|turn up|raise|lift|boost) (the |)[T] ([M]|) " + PLS),
        (5, "<PRE> (make|turn|set|get) (the |)[T] ([M] |)(brighter|lighter) " + PLS),
        (2, "(the |)[T] ([M] |)brighter " + PLS),
        (2, "<PRE> (turn|bring) (the |)[T] up ([M]|)"),
        (1, "<PRE> (increase|raise|up) the brightness (in the [ROOM]|of the [T]|) ([M]|)"),
        (1, "<PRE> more light in the [ROOM] " + PLS),
        (1, "(the |)[T] (is|are|seems|looks) (too |a bit too |way too |far too |)(dark|dim|gloomy)"),
        (1, "it(s| is) (a bit |too |very |way too |)(dark|dim|gloomy) in (the |)[ROOM]"),
        (1, "(the |)[T] could be ([M] |)brighter"),
        (1, "(the |)[T] needs to be ([M] |)brighter"),
        (4, "<PRE> ([M] |)(brighter|lighter) (still|again|please|than that|)"),
        (3, "<PRE> (make|turn|get) " + IT + " ([M] |)(brighter|lighter) (still|again|)"),
        (2, "<PRE> (brighten|turn up|raise) " + IT + " (up |)([M]|)"),
        (1, "(too dark|still too dark|its too dark|not bright enough|more light)"),
    ],
    "lights_dimmer": [
        (1, "<PRE> (dim|turn down) the [CROOM] ([M]|)"),
        (5, "<PRE> (dim|darken|lower|turn down|reduce|soften) (the |)[T] ([M]|) " + PLS),
        (5, "<PRE> (make|turn|set|get) (the |)[T] ([M] |)(dimmer|darker|less bright|softer) " + PLS),
        (2, "(the |)[T] ([M] |)(dimmer|darker) " + PLS),
        (2, "<PRE> (turn|bring) (the |)[T] down ([M]|)"),
        (1, "<PRE> (decrease|lower|reduce|drop) the brightness (in the [ROOM]|of the [T]|) ([M]|)"),
        (1, "(the |)[T] (is|are|seems|looks) (too |a bit too |way too |far too |really |so )(bright|harsh|glaring)"),
        (1, "it(s| is) (a bit |too |very |way too |)bright in (the |)[ROOM]"),
        (1, "<PRE> less light in the [ROOM]"),
        (4, "<PRE> ([M] |)(dimmer|darker|less bright) (still|again|please|than that|)"),
        (3, "<PRE> (make|turn|get) " + IT + " ([M] |)(dimmer|darker|less bright) (still|again|)"),
        (2, "<PRE> (dim|darken|turn down|lower) " + IT + " (down |)([M]|)"),
        (1, "(too bright|still too bright|its too bright|way too bright)"),
    ],
    "lights_white": [
        (3, "<PRE> (make|set|turn) the [CROOM] [TONE] " + PLS),
        (5, "<PRE> (set|make|turn|change|switch|put) (the |)[T] (to |)(a |)[TONE] (light|)" + PLS),
        (3, "(the |)[T] (to |)[TONE] " + PLS),
        (2, "<PRE> [TONE] (light |lights |white |)in the [ROOM] " + PLS),
        (2, "<PRE> (give me|i want|can i (get|have)|i(d| would) like) (a |)[TONE] (light|white|) (in the [ROOM]|for the [T]|)"),
        (1, "<PRE> can (the |)[T] be (a |)[TONE] (white|)"),
        (1, "<PRE> (change|set) the (colour temperature|color temperature|white tone|tone|white) (of|in) the [T] to [TONE]"),
        (3, "<PRE> (make|set|turn) " + IT + " (a |)[TONE] (white|) (please|)"),
        (1, "(a |)[TONE] (please|white please|)"),
    ],
    "lights_color": [
        (5, "<PRE> (set|make|turn|change|switch|put) (the |)[T] (to |)[COL] " + PLS),
        (3, "(the |)[T] (to |)[COL] " + PLS),
        (2, "<PRE> (change|set) the (colour|color) of (the |)[T] to [COL]"),
        (2, "<PRE> (set|change) (the |)[T] (colour|color) to [COL]"),
        (1, "<PRE> can (the |)[T] (go|be|turn) [COL]"),
        (1, "<PRE> [COL] (light |lights |)in the [ROOM] " + PLS),
        (3, "<PRE> (make|set|turn) " + IT + " [COL] (please|)"),
    ],
    "scene_activate": [
        (5, "<PRE> (activate|start|run|set|enable|put on|launch|trigger|load|apply|go to|switch to|change to|use) (the |)[S] (scene|mode|lighting|lights|) " + PLS),
        (3, "[S] (scene|mode) (please|)"),
        (2, "<PRE> (set|change) the (scene|lighting|mood) to [S]"),
        (2, "(it(s| is) |)[S] (time|)"),
        (1, "<PRE> (lets|let us|let's) (have|use|do) (the |)[S] (scene|lighting|mode|)"),
        (1, "<PRE> (can you |)set (things|everything|the lights) up for [S]"),
        (1, "i(d| would) like [S] (mode|lighting|scene) " + PLS),
        (1, "<PRE> (the |)[S] scene (on|)"),
        (1, "<PRE> (turn|switch) on (the |)[S] (scene|mode)"),
    ],
    "tv_on": [
        (5, "<PRE> " + ON + " (the |)[TV] " + PLS),
        (4, "<PRE> (turn|switch|put|power) (the |)[TV] on " + PLS),
        (2, "(the |)[TV] on"),
        (1, "<PRE> wake (up |)the [TV]"),
        (1, "<PRE> (start|fire up|boot up) the [TV]"),
    ],
    "tv_off": [
        (5, "<PRE> " + OFF + " (the |)[TV] " + PLS),
        (4, "<PRE> (turn|switch|put|power|shut) (the |)[TV] off " + PLS),
        (2, "(the |)[TV] off"),
        (1, "we(re| are) (done|finished) (watching|with the [TV])"),
        (1, "<PRE> (put|send) the [TV] to (sleep|standby)"),
        (1, "<PRE> (kill|shut down) the [TV]"),
    ],
    "tv_play": [
        (4, "<PRE> (play|resume|continue|unpause|carry on|keep playing|start playing|hit play|press play|go on) (the (show|film|movie|programme|program|episode|video)|it|the [TV]|) " + PLS),
        (1, "<PRE> (resume|continue) (playback|playing|watching)"),
        (1, "(play|resume|continue) (on the [TV]|)"),
    ],
    "tv_pause": [
        (4, "<PRE> (pause|hold|freeze) (the (show|film|movie|programme|program|episode|video|tv|telly)|it|the [TV]|) (for a (second|sec|moment|minute)|) " + PLS),
        (1, "<PRE> stop (the (show|film|movie|programme|episode|video)|it) for a (second|sec|moment|minute)"),
        (2, "<PRE> pause (it|that|this|the [TV]|) (please|)"),
        (1, "<PRE> (hold on|wait) pause (it|)"),
        (1, "(hit|press) pause"),
    ],
    "tv_stop": [
        (3, "<PRE> stop (playback|playing|the playback|the video|watching|it|the [TV]|) " + PLS),
        (1, "<PRE> (end|stop) (the show|the film|the movie|playback)"),
    ],
    "tv_next": [
        (3, "<PRE> (next|skip|skip ahead to the next|go to the next|play the next|skip to the next) (episode|one|track|video|chapter|) " + PLS),
        (1, "<PRE> skip (this|this one|this episode|it|to the next one)"),
    ],
    "tv_previous": [
        (3, "<PRE> (previous|last|go back to the previous|play the previous|go to the last) (episode|one|track|video|chapter) " + PLS),
        (1, "previous"),
    ],
    "tv_rewind": [
        (3, "<PRE> (rewind|go back a bit|skip back|jump back) (the (show|film|movie|video)|it|a bit|a little|) " + PLS),
    ],
    "tv_fast_forward": [
        (3, "<PRE> (fast forward|skip ahead|skip forward|jump ahead|forward) (the (show|film|movie|video)|it|a bit|a little|) " + PLS),
    ],
    "tv_mute": [
        (3, "<PRE> (mute|silence) (the |)([TV]|sound|audio|volume|it|) " + PLS),
        (1, "<PRE> (turn|switch) (the sound|the audio|the volume) off (on the [TV]|)"),
        (1, "<PRE> (turn|switch) off the (sound|audio) (on the [TV]|)"),
        (1, "<PRE> (no sound|kill the sound|cut the sound) (please|)"),
    ],
    # Mute and unmute are separate since the TV tool follows the TV's reported mute flag (the key only flips it).
    "tv_unmute": [
        (3, "<PRE> unmute (the |)([TV]|sound|audio|volume|it|) " + PLS),
        (2, "<PRE> (turn|switch|put) (the sound|the audio|the volume) back on (on the [TV]|)"),
        (1, "<PRE> (the |)(sound|audio) back on (please|)"),
        (1, "<PRE> take (the [TV]|the sound|the volume) off mute"),
        (1, "<PRE> (bring|get) (the sound|the audio) back (on the [TV]|)"),
    ],
    "tv_volume_up": [
        (4, "<PRE> (turn|crank|bring) (the |)([TV] |)(volume|sound) up ([VM]|) " + PLS),
        (3, "<PRE> (volume|sound) up ([VM]|) (on the [TV]|)"),
        (3, "<PRE> (raise|increase|turn up|up|boost) (the |)([TV] |)(volume|sound) ([VM]|) " + PLS),
        (2, "<PRE> (louder|a bit louder|make it louder|make the [TV] louder) " + PLS),
        (1, "i can(t|not) hear (the [TV]|it|anything|a thing)"),
        (1, "(the |)[TV] (is|s) too quiet"),
    ],
    "tv_volume_down": [
        (4, "<PRE> (turn|bring) (the |)([TV] |)(volume|sound) down ([VM]|) " + PLS),
        (3, "<PRE> (volume|sound) down ([VM]|) (on the [TV]|)"),
        (3, "<PRE> (lower|decrease|turn down|reduce|drop) (the |)([TV] |)(volume|sound) ([VM]|) " + PLS),
        (2, "<PRE> (quieter|a bit quieter|make it quieter|make the [TV] quieter|not so loud) " + PLS),
        (1, "it(s| is) (too|way too|so|really) loud"),
        (1, "(the |)[TV] (is|s) (too|way too|so) loud"),
    ],
    "tv_set_volume": [
        (4, "<PRE> (set|put|turn|change) (the |)([TV] |)volume (to|at) [V] " + PLS),
        (2, "<PRE> ([TV] |)volume (to |at |)[V]"),
        (1, "<PRE> (make|set) the [TV] volume [V]"),
    ],
    "tv_home": [(3, "<PRE> (go |)(home|to the home screen|back to the home screen|to home) (on the [TV]|) " + PLS),
                (1, "<PRE> (press|hit) (the |)home (button|)")],
    "tv_back": [(3, "<PRE> (go back|back|press back|hit back|back button|go back a screen) (on the [TV]|) " + PLS)],
    "tv_up": [(2, "<PRE> (up|go up|move up|press up|scroll up) (on the [TV]|)")],
    "tv_down": [(2, "<PRE> (down|go down|move down|press down|scroll down) (on the [TV]|)")],
    "tv_left": [(2, "<PRE> (left|go left|move left|press left) (on the [TV]|)")],
    "tv_right": [(2, "<PRE> (right|go right|move right|press right) (on the [TV]|)")],
    "tv_select": [(2, "<PRE> (select|select it|select that|press ok|press enter|hit ok|hit enter|click it|choose that|enter) (on the [TV]|)")],
    "tv_menu": [(2, "<PRE> (open the |show the |)menu (on the [TV]|) " + PLS)],
    "tv_settings": [(2, "<PRE> (open|show|go to) (the |)([TV] |)settings (on the [TV]|)")],
    "tv_channel_up": [(2, "<PRE> (next channel|channel up|change the channel|go up a channel|switch channel) (on the [TV]|)")],
    "tv_channel_down": [(2, "<PRE> (previous channel|channel down|last channel|go down a channel|go back a channel) (on the [TV]|)")],
    "tv_open_app": [
        (5, "<PRE> (open|launch|start|put on|load|fire up|go to|switch to|bring up|run) [A] (on the [TV]|) " + PLS),
        (2, "<PRE> put [A] on (the [TV]|)"),
        (1, "<PRE> (i want to|lets|let's|can we) watch (something on |)[A] (on the [TV]|)"),
        (1, "[A] (on the [TV]|please)"),
        (2, "<PRE> [A] on the [TV] (please|)"),
        (2, "<PRE> (open|launch|start|load) (the |)[A] app (on the [TV]|) " + PLS),
        (1, "<PRE> (get|pull|bring) up [A] (on the [TV]|)"),
        (1, "<PRE> (i want to|i wanna|lets|let's) (watch|put on|use) [A] (on the [TV]|)"),
        (1, "<PRE> (can you |could you |)(go|switch|change|flip) (over |)to [A] (on the [TV]|)"),
    ],
    "timer_start": [
        (6, "<PRE> (set|start|create|make|put on|add) (a |an |the |)(timer|countdown) (for|of|) [DUR] " + PLS),
        (4, "<PRE> (set|start|create|make|put on) (a |an |)[DURA] (timer|countdown) " + PLS),
        (2, "<PRE> (set|start|create) (a |an |the |)[LAB] timer (for|of) [DUR]"),
        (2, "<PRE> (set|start) (a |)timer (for|of) [DUR] for (the |my |)[LAB]"),
        (1, "<PRE> (set|start) (a |)[DURA] timer for (the |my |)[LAB]"),
        (2, "(timer|countdown) [DUR] (please|)"),
        (1, "<PRE> time (the |my |)[LAB] for [DUR]"),
        (1, "<PRE> (count down|countdown) (from |)[DUR]"),
        (1, "<PRE> (remind me|tell me|let me know|wake me|give me a shout|alert me) in [DUR]"),
        (1, "<PRE> i need a timer (for (the |my |)[LAB] |)(for |)[DUR]"),
        (1, "[DUR] (timer|on the timer) (please|)"),
    ],
    "timer_cancel": [
        (4, "<PRE> (cancel|stop|clear|delete|remove|end|kill|turn off|switch off|get rid of) (the |my |all |all the |all my |)(timers?|countdown) " + PLS),
        (1, "<PRE> (never mind|forget) the timer (cancel it|)"),
        (1, "<PRE> (cancel|stop) the [LAB] timer"),
    ],
    "timer_status": [
        (3, "<PRE> how (much|long) (time |)(is |)(left|remaining) (on (the|my) (timer|countdown)|)"),
        (2, "<PRE> (timer status|check the timer|whats the timer at|how is the timer doing|how long until the timer (goes off|rings|ends))"),
        (1, "<PRE> how (much longer|long) (on|for) the [LAB]"),
        (1, "<PRE> how long (is |)left on the [LAB] (timer|)"),
        (1, "is the timer (still |)(running|going|on)"),
    ],
    "time_time": [
        (4, "<PRE> (what|whats|what is) (the |)time (is it|now|right now|)"),
        (2, "<PRE> (tell me|give me|do you have|have you got|got) the time " + PLS),
        (1, "(time|the time|current time) (please|)"),
        (1, "<PRE> what time (is it|do you have)"),
    ],
    "time_date": [
        (3, "<PRE> (what|whats|what is) (the |todays |today's |)date (today|is it|)"),
        (2, "<PRE> (what|which) day (is it|is today|of the week is it) (today|)"),
        (1, "<PRE> (tell me|give me) the date"),
        (1, "<PRE> what(s| is) the day today"),
    ],
    "weather": [
        (5, "<PRE> (what|whats|what is|how|hows|how is) the (weather|forecast) (like |going to be |looking |)(in [P] |for [P] |)([D]|)"),
        (2, "<PRE> (weather|forecast) (in [P] |for [P] |)([D]|)"),
        (2, "<PRE> (will|is) it (going to |)(rain|be raining|snow|be sunny|be cold|be hot|be warm|be windy|be nice) ([D]|) (in [P]|)"),
        (1, "<PRE> (do|will) i need (an umbrella|a coat|a jacket|sunscreen|a jumper) ([D]|)"),
        (1, "<PRE> should i take (an umbrella|a coat|a jacket) ([D]|)"),
        (1, "<PRE> how (cold|hot|warm) (is it|will it be) (outside |)(in [P] |)([D]|)"),
        (1, "<PRE> whats the temperature (outside |)(in [P] |)([D]|)"),
        (1, "<PRE> (is it|its) raining (outside|)"),
        (1, "<PRE> (tell me|give me) the (weather|forecast) (for [P] |in [P] |)([D]|)"),
    ],
    "news": [
        (3, "<PRE> (what|whats|what is|what are) (the |in the |)(news|headlines|latest news|top stories) (today|)"),
        (2, "<PRE> (read|tell|give) (me |us |)the (news|headlines|latest news|latest headlines|top stories) " + PLS),
        (1, "(news|headlines|the news) (please|)"),
        (1, "<PRE> (whats|what is) (happening|going on) in the world"),
        (1, "<PRE> any (news|headlines) (today|)"),
    ],
    "home_status": [
        (1, "<PRE> (is|are) the [CROOM] (on|off|still on)"),
        (3, "<PRE> (is|are) (the |)[T] (still |)(on|off)"),
        (2, "<PRE> (which|what) lights are (on|still on)"),
        (1, "<PRE> (did i|have i) (leave|left) (the [T]|any lights|anything) on"),
        (1, "<PRE> (is|are) (anything|any lights|any of the lights) (on|still on)"),
        (1, "<PRE> (whats|what is) on (right now|at the moment|)"),
        (1, "<PRE> is the [TV] (on|off)"),
        (1, "<PRE> (status|home status|whats the status of the lights)"),
    ],
    # Alarms, reminders and lists: the "alarm", "reminder" and "lists" tools (core/TimeTools.kt).
    # Times, days and items are passed on as said; the tools read the time words themselves.
    "alarm_set": [
        (6, "<PRE> (set|make|create|add|put on|put|start) (an |a |my |the |)(alarm|wake up call|wake-up call) (for|at|to go off at|to ring at|) [ATIME] ([ADAY]|on [WDAY]|[WDAY]|) " + PLS),
        (2, "<PRE> (set|make|create|put on) (an |a |my |the |)(alarm|wake up call) (for|at) [ATIME] ([ADAY]|for [ADAY]|on [WDAY]) (please|)"),
        (2, "<PRE> (set|make|create|put on) (an |a |my |the |)(alarm|wake up call) ([ADAY]|for [ADAY]|on [WDAY]) (for|at) [ATIME] (please|)"),
        (4, "<PRE> (wake|get) me (up |)(at|for|by|) [ATIME] ([ADAY]|on [WDAY]|[WDAY]|) " + PLS),
        (1, "<PRE> (wake|get) me (up |)[ADAY] at [ATIME]"),
        (2, "<PRE> (alarm|wake up call|wake-up call) (for |at |)[ATIME] ([ADAY]|on [WDAY]|[WDAY]|) (please|)"),
        (1, "<PRE> alarm ([ADAY]|for [ADAY]|on [WDAY]) (at|for) [ATIME]"),
        (2, "<PRE> i (need|want|have|got) to (get up|wake up|be up) (at|by) [ATIME] ([ADAY]|on [WDAY]|[WDAY]|)"),
        (1, "<PRE> i (need|want) an alarm (at|for) [ATIME] ([ADAY]|on [WDAY]|[WDAY]|)"),
        (2, "<PRE> (set|make) (a|an) [ATIME2] alarm ([ADAY]|for [ADAY]|on [WDAY]|)"),
        (1, "<PRE> (put|set|stick) (an|a|the) alarm on (for|at) [ATIME] ([ADAY]|on [WDAY]|[WDAY]|)"),
        # Repeating alarms.
        (3, "<PRE> (set|make|create|put on) (an |a |my |)(alarm|wake up call) (for|at) [ATIME] [REP] " + PLS),
        (2, "<PRE> (wake|get) me (up |)at [ATIME] [REP]"),
        (2, "<PRE> (set|make|create) (a|an) [REPA] alarm (for|at) [ATIME]"),
        (1, "<PRE> alarm [REP] at [ATIME]"),
        (1, "<PRE> (set|make) (an |a |)alarm [REP] (at|for) [ATIME]"),
        # Named alarms.
        (2, "<PRE> (set|make|create) (an |a |)alarm (for|at) [ATIME] (called|named|labelled|labeled) [ALAB] ([ADAY]|on [WDAY]|[WDAY]|)"),
        (2, "<PRE> (set|make|create) (a|an) [ALAB] alarm (for|at) [ATIME] ([ADAY]|on [WDAY]|[WDAY]|)"),
        (1, "<PRE> (wake|get) me (up |)at [ATIME] (for|for my) [ALAB]"),
    ],
    "alarm_cancel": [
        (4, "<PRE> (cancel|delete|remove|turn off|switch off|clear|get rid of|disable|kill|scrap) (my |the |)(alarm|wake up call) " + PLS),
        (2, "<PRE> (cancel|delete|remove|turn off|switch off|disable) (my |the |)(alarm|wake up call) (for|on) [ADAY]"),
        (2, "<PRE> (cancel|delete|remove|turn off|switch off|disable) [ADAYS] alarm"),
        (3, "<PRE> (cancel|delete|remove|turn off|switch off|disable|get rid of) (my |the |)[ATIME2] alarm (please|)"),
        (3, "<PRE> (cancel|delete|remove|turn off|switch off|disable) (my |the |)(alarm|alarms) (for|at|set for) [ATIME] (please|)"),
        (2, "<PRE> (i|we) do(nt|n't| not) need (my |the |)(alarm|wake up call) (anymore|any more|tomorrow|now|)"),
        (1, "<PRE> (no alarm|dont wake me|don't wake me|do not wake me) (up |)(tomorrow|in the morning|)"),
        (1, "<PRE> (never mind|forget) the alarm"),
    ],
    "alarm_cancel_all": [
        (4, "<PRE> (cancel|delete|remove|clear|turn off|switch off|get rid of|disable) (all|all of|every|each) (my |the |of my |of the |)(alarms|alarm) " + PLS),
        (2, "<PRE> (clear|wipe|delete|remove) (my|the) alarms"),
        (1, "<PRE> (no more alarms|get rid of all alarms|clear all alarms)"),
    ],
    "alarm_list": [
        (4, "<PRE> (what|which) alarms (do i have|have i got|are set|are on|did i set|are there)"),
        (3, "<PRE> (do i have|have i got|are there|is there) (any |an |)(alarms|alarm) (set|on|) ([ADAY]|for [ADAY]|)"),
        (2, "<PRE> (when|what time) is my (next |)alarm (set for|for|)"),
        (1, "<PRE> when(s|'s| is) my (next |)alarm"),
        (2, "<PRE> (list|show me|tell me|read out|read) (all |)my alarms"),
        (1, "<PRE> (is|are) my (alarm|alarms) (set|on)"),
        (1, "<PRE> (any|got any) alarms ([ADAY]|)"),
        (1, "<PRE> (did|have) i (set|got) (an|any) (alarm|alarms) ([ADAY]|for [ADAY]|)"),
        (1, "<PRE> what(s|'s| is) my alarm (set to|)"),
        (1, "<PRE> what time (do|have) i (have |got |)to get up ([ADAY]|)"),
        (1, "<PRE> (which|what) alarms are (on|set|active) (right now|at the moment|)"),
        (1, "<PRE> alarms (please|)"),
    ],
    "alarm_stop": [
        (4, "<PRE> (stop|silence|dismiss|quiet|shut off|mute) (the |that |this |)(alarm|ringing|beeping|noise|buzzing|alarm sound) " + PLS),
        (2, "<PRE> (stop|quit) (ringing|beeping|buzzing)"),
        (1, "<PRE> (turn|switch|shut) (that|the|this) (noise|alarm|beeping|ringing) off"),
        (1, "<PRE> shut (the|that) alarm up"),
        (2, "(ok |okay |alright |)(im|i'm|i am|were|we're|we are) (up|awake|getting up)(,|) (stop it|stop the alarm|you can stop|turn it off|)"),
        (1, "(thats|that's|that is) enough (alarm|ringing|beeping|noise)"),
        (1, "(quiet|stop) alarm"),
        (1, "(enough|ok enough|alright enough|okay im up)"),
    ],
    "alarm_snooze": [
        (4, "<PRE> (snooze|snooze it|snooze the alarm|hit snooze|press snooze) (for [SNZ]|) " + PLS),
        (2, "<PRE> snooze (it |the alarm |)for (another |)[SNZ]"),
        (2, "<PRE> (give me|just|) (another |)[SNZM] more minutes (please|)"),
        (1, "<PRE> [SNZM] more minutes"),
        (1, "<PRE> (let me sleep|let me have) (another |)[SNZ] (more|longer|)"),
        (1, "(snooze|snooze please|snooze it)"),
    ],
    "reminder_set": [
        (6, "<PRE> remind me (to|that|about) [TASK] (at [ATIME]|in [DUR]|) ([ADAY]|on [WDAY]|[WDAY]|) " + PLS),
        (3, "<PRE> remind me (at [ATIME]|in [DUR]) (to|that|about) [TASK]"),
        (2, "<PRE> remind me ([ADAY]|on [WDAY]) (at [ATIME] |)(to|that|about) [TASK]"),
        (2, "<PRE> remind me ([ADAY]|on [WDAY]) (to|about) [TASK] at [ATIME]"),
        (1, "<PRE> remind me (to|about) [TASK] ([ADAY]|on [WDAY]) at [ATIME]"),
        (2, "(at [ATIME]|in [DUR]|[ADAY] at [ATIME]) remind me (to|that|about) [TASK]"),
        (3, "<PRE> (set|create|add|make|give me|put in) a reminder (for [ATIME]|at [ATIME]|in [DUR]|for [ADAY] at [ATIME]|) (to|for|about|that) [TASK] (at [ATIME]|in [DUR]|)"),
        (1, "<PRE> reminder (at [ATIME]|in [DUR]|for [ATIME]) (to|about|that) [TASK]"),
        (2, "<PRE> (dont|don't|do not) let me forget to [TASK] (at [ATIME]|in [DUR]|) ([ADAY]|)"),
        (1, "<PRE> make sure i (remember to|dont forget to) [TASK] (at [ATIME]|in [DUR]|) ([ADAY]|)"),
    ],
    "reminder_list": [
        (4, "<PRE> (what|which) reminders (do i have|have i got|are set|are there|did i set)"),
        (3, "<PRE> (what are|tell me|read|read me|read out|list|show me|check) my reminders"),
        (2, "<PRE> (do i have|have i got|are there|got) any reminders (set|) ([ADAY]|)"),
        (1, "<PRE> (any|got any) reminders ([ADAY]|)"),
        (1, "<PRE> what (have i got|do i have|did i need) to remember"),
        (1, "<PRE> what did i ask you to remind me (about|of)"),
        (1, "<PRE> what(s|'s| is) on my reminders"),
        (1, "<PRE> reminders (please|)"),
    ],
    "reminder_cancel": [
        (4, "<PRE> (cancel|delete|remove|forget|clear|get rid of|drop) (the|my) reminder (about|to|for) [ABT] " + PLS),
        (3, "<PRE> (cancel|delete|remove|forget|clear|get rid of|drop) (the|my) [ABT] reminder"),
        (2, "<PRE> (i|we) do(nt|n't| not) need the [ABT] reminder (anymore|any more|)"),
        (2, "<PRE> (stop|dont|don't) (remind|reminding) me (about|to) [ABT]"),
        (1, "<PRE> (cancel|delete|remove) (my |the |)reminder"),
        (1, "<PRE> no need to remind me (about|to) [ABT] (anymore|any more|)"),
    ],
    "reminder_cancel_all": [
        (4, "<PRE> (cancel|delete|remove|clear|get rid of|wipe) (all|all of|every|each) (my |the |of my |of the |)(reminders|reminder) " + PLS),
        (2, "<PRE> (clear|wipe|delete|remove) (my|the) reminders"),
        (1, "<PRE> no more reminders"),
    ],
    "list_add": [
        (6, "<PRE> (add|put|stick|write|pop|chuck|throw) [ITEM] (on|to|onto|in) (the |my |our |)[LIST] (list|) " + PLS),
        (3, "<PRE> (add|put|stick|pop) [ITEM] (on|to|onto) (the |my |our |)list " + PLS),
        (2, "<PRE> (add|put down|write down) [ITEM] (please|)"),
        (2, "<PRE> (the |my |)[LIST] list(,|) add [ITEM]"),
        (1, "<PRE> [ITEM] (on|to) the [LIST] list (please|)"),
        (2, "(we|i) need (some |more |)[ITEM] (please|)"),
        (1, "<PRE> write down that (we|i) need [ITEM]"),
        (2, "(were|we're|we are|im|i'm|i am) (out of|running low on|low on|nearly out of) [ITEM](,|) (add it|add them|put it|put them) (to|on) the ([LIST] |)list"),
        (1, "(we|i) (ran|have run|are) out of [ITEM](,|) (add it|put it) (to|on) the ([LIST] |)list"),
        # To-do items, usually with the list's name.
        (4, "<PRE> (add|put|stick|write) [TODO] (on|to|onto) (the |my |our |)[TLIST] (list|) " + PLS),
        (2, "<PRE> (the |my |)[TLIST] list(,|) add [TODO]"),
        (1, "<PRE> [TLIST](:|,|) [TODO]"),
        (1, "<PRE> new [TLIST](:|,|) [TODO]"),
        (2, "i (need|have|got) to [TODO](,|) (add|put) it (to|on) (the |my |)[TLIST] (list|)"),
    ],
    "list_remove": [
        (5, "<PRE> (remove|take|delete|cross|tick|scratch|strike) [ITEM] (off|from|off of) (the |my |our |)([LIST] list|[LIST]|list) " + PLS),
        (2, "<PRE> (cross|tick|take|scratch) off (the |)[ITEM] (from the list|)"),
        (1, "<PRE> (take|cross|tick) [ITEM] off"),
        (2, "(ive|i've|i have|weve|we've|we have) (got|bought|picked up|already got|already have) (the |)[ITEM](,|) (take|cross|tick) (it|them) off (the |)([LIST] |)list"),
        (1, "(got|we have|we already have|i already have) (the |)[ITEM](,|) (remove|take) (it|them) (from|off) the ([LIST] |)list"),
        (2, "(we|i) do(nt|n't| not) need [ITEM] (any more|anymore|after all)"),
        (3, "<PRE> (remove|take|delete|cross|tick) [TODO] (off|from) (the |my |our |)[TLIST] (list|) " + PLS),
        (1, "<PRE> (tick off|cross off|mark) [TODO] (as done|as finished|)"),
        (1, "(ive|i've|i have|weve|we've|we have) (done|finished) [TODO](,|) (take|cross|tick) it off (the |my |)[TLIST] (list|)"),
    ],
    "list_show": [
        (4, "<PRE> (whats|what's|what is|what have we got|what have i got|whats left|what's left|what is left) on (the |my |our |)([LIST] |)list"),
        (3, "<PRE> (read|tell me|show me|read out|read me|give me|check) (the |my |our |)([LIST] |)list"),
        (2, "<PRE> what do (i|we) need (from the shops|from the shop|to buy|to get|at the shops|)"),
        (1, "<PRE> (do|does) (we|anyone) need anything (from the shops|)"),
        (1, "<PRE> is there anything on (the |my |)([LIST] |)list"),
        (1, "<PRE> (the |my |)[LIST] list (please|)"),
        (2, "<PRE> (whats|what's|what is) on (the |my |our |)[TLIST] (list|)"),
        (1, "<PRE> (read|tell me|show me|read me) (the |my |)[TLIST] (list|)"),
        (1, "<PRE> what do i have [TLISTV] (today|)"),
        (1, "<PRE> what [TLISTN] do i have (today|)"),
    ],
    "list_clear": [
        (4, "<PRE> (clear|empty|wipe|reset|erase|scrap|clear out|delete|get rid of) (the |my |our |)([LIST] |)list " + PLS),
        (2, "<PRE> (delete|remove|clear) everything (on|from|off) (the |my |our |)([LIST] |)list"),
        (1, "<PRE> start a new [LIST] list"),
        (1, "(ive|i've|i have|weve|we've|we have) done the shopping(,|) (clear|empty) the list"),
        (2, "<PRE> (clear|empty|wipe|reset|delete everything on) (the |my |our |)[TLIST] (list|)"),
    ],
    "run_routine": [
        (4, "<PRE> (run|start|do|activate|trigger|begin|play) (the |my |our |)[R] routine " + PLS),
        (2, "<PRE> [R] routine (please|now|)"),
        (1, "<PRE> (its|it is|time for) [R] (routine|)"),
        (1, "<PRE> (kick off|turn on|can you run|can you do) (the |my |)[R] routine"),
        (1, "<PRE> (run|start|do|begin|trigger|kick off) (the |my |)[RN] (now|please|)"),
    ],
    "followup_target": [
        (4, "(and|also|and also|and now|now) (the |in the |)[T] (too|as well|also|)"),
        (3, "(what about|how about) (the |)[T]"),
        (2, "(same for|same in|same with|the same for|do the same (for|in|with)) (the |)[T]"),
        (3, "(the |)[T] (too|as well|also)"),
        (1, "(the |)[T]"),
        # The answer to "which one do you mean?".
        (2, "(the |)[ONE] one (please|)"),
    ],
    "undo": [
        (4, "<PRE> (undo|revert|reverse) (that|it|this|the last (one|thing|change)|) " + PLS),
        (2, "<PRE> (put|change|set|turn|switch) (it|them|those|that|these|the lights|everything) back (the way (it|they) (was|were)|how (it|they) (was|were)|to how (it|they) (was|were)|as (it|they) (was|were)|)"),
        (2, "<PRE> (put|set) (it|them|everything|the lights) back (please|)"),
        (1, "<PRE> (go back to how it was|as you were|back to how it was|back to before|cancel that change)"),
        (1, "(no |actually |)(undo|revert) (that|)"),
        (2, "(no|no no|nope|oh no|no wait|no sorry)(,|) (go back|back|put it back|change it back|take it back|back again|go back please|put them back)"),
    ],
    # Corrections of the previous command. The assistant takes the last change back and repeats it
    # with the new target; "the other one" takes it back and asks; "not that much" halves it.
    "correct_target": [
        (4, "<OOPS>(,|) (i meant|i mean|i said|i wanted|i asked for|meant) (the |)[T]( (please|instead|not that one|)|)"),
        (3, "<OOPS>(,|) (the |)[T] (instead|please|i said|not that|)"),
        (3, "(no |no, |)not the <TW>(,|) the [T]( (please|i said|)|)"),
        (2, "(no |sorry |)(i meant|i mean|i said) the [T](,|) not the <TW>"),
        (1, "wrong (room|light|lamp|one|lights)(,|) (i meant|i mean|i said|i wanted|its|it's|it was) (the |)[T]"),
        (1, "(thats|that's|that is|that was) the wrong (room|light|lamp|one)(,|) (i meant |i wanted |its |it's |)(the |)[T]"),
        (1, "(do|switch|change|try|i wanted) the [T] instead"),
        (1, "(the |)[T] instead( please|)"),
        (1, "<OOPS>(,|) the [ONE] one (please|)"),
    ],
    "correct_other": [
        (4, "<OOPS>(,|) (the other one|the other|the other light|the other lamp|the other lights|the other room|not that one|not that|not those|not them|the other ones)( please|)"),
        (2, "(i meant|i mean|i said|i wanted) the other (one|light|lamp|room|ones)"),
        (3, "(wrong one|wrong light|wrong lamp|wrong lights|wrong room|thats the wrong one|that's the wrong one|that's the wrong light|not that one|that's not the one|thats not the right one|not the right one|wrong)( (sorry|again|)|)"),
        (1, "(no|nope)(,|) not the [T]"),
    ],
    "correct_less": [
        (4, "(not that much|not so much|not quite that much|not as much|too much|that's too much|thats too much|that is too much|way too much|a bit too much|thats a bit much|that's a bit much|less than that|not that far|too far|that's too far|a bit less|a little less|slightly less)( (please|sorry|)|)"),
        (2, "(no|whoa|woah|oops|hang on|wait|easy|steady)(,|) (not that much|too much|that's too much|less than that|not so much|a bit less|too far)"),
    ],
    # Too vague to act on: the assistant asks what to do.
    "ask": [
        (4, "(do the thing|do that thing|do the usual|the usual|you know what to do|do your thing|do it|do something|sort it out|fix it|make it better|make it nicer|make it nice|change it|change that|do the needful)( (please|in here|for me|now)|)"),
        (2, "<PRE> (sort|fix|change|adjust|do) (something|it|that|things) (in here|for me|please|)"),
        (2, "<PRE> (make|get) (it|things|the [ROOM]) (better|nicer|right|different|less boring) (in here|please|)"),
        (1, "<PRE> (help|help me) with the [T] (please|)"),
        (2, "(turn|switch|put|make|set|change) (it|that|them|the [T])"),
        (1, "(the thing|that thing|you know|the usual thing)"),
    ],
}

# Sentences that ask for nothing: the assistant answers at once and does nothing. Negations,
# reported speech, talk to someone else, descriptions, plans and "I'll do it myself". Their words
# are never labelled; the names in them are random, so the model learns the frame, not the name.
NOTHING = [
    # Negation.
    (5, "<NEG> (turn|switch|put|shut|flip) (on|off) the [T] (please|yet|now|tonight|today|)"),
    (3, "<NEG> (turn|switch|put) the [T] (on|off) (please|yet|now|again|)"),
    (2, "<NEG> (dim|touch|change|brighten|adjust|mess with) the [T] (please|)"),
    (2, "(leave|keep) the [T] (on|off|as it is|as they are|alone|like that|how it is) (please|for now|tonight|)"),
    (2, "(no need to|there's no need to|theres no need to|you don't need to|you dont need to|you don't have to|you dont have to) (turn|switch|put) (on|off) the [T]"),
    (1, "(no need to|you don't have to|you dont have to) (turn|switch) the [T] (on|off)"),
    (1, "<NEG> (pause|stop|turn off|mute|switch off|turn on|change the channel on) (the [TV]|it|that) (yet|please|)"),
    (1, "<NEG> (set|start) (a|the|an) (timer|alarm) (yet|please|)"),
    (1, "<NEG> (add|put) [ITEM] on the (shopping |)list"),
    (1, "<NEG> (activate|start|put on) the [S] (scene|) (yet|)"),
    (1, "<NEG> (open|put on|start|launch) [A] (yet|please|)"),
    (1, "the kids are (watching|on) [A] (in the [ROOM]|again|)"),
    # Reported speech.
    (3, "<PER> (turned|switched|put) (on|off) the [T] (earlier|yesterday|last night|this morning|again|an hour ago|)"),
    (2, "<PER> (turned|switched) the [T] (on|off) (earlier|again|already|)"),
    (2, "<PER> (told|asked) me to (turn|switch) (on|off) the [T]"),
    (2, "<PER> (said|says) (to|we should|i should|you should) (turn|switch) (on|off) the [T]"),
    (1, "<PER> (wants|wanted) me to (turn|switch) (on|off) the [T]"),
    (1, "<PER> (always|never|keeps|keep) (turning|leaving|switching|turns|leaves|switches) the [T] (on|off)"),
    (1, "i (told|asked) <PER> to (turn|switch) (on|off) the [T]"),
    # Talking to someone else.
    (1, "<VOC>(,|) (can you|could you|will you|would you|please|) (turn|switch|put) (on|off) the [T] (please|)"),
    (1, "<VOC>(,|) (can you|could you|please|) (turn|switch) the [T] (on|off) (please|)"),
    (1, "(go and |can you |could you |)ask <PER2> to (turn|switch) (on|off) the [T]"),
    # Descriptions without a request.
    (2, "(the |)[T] (is|are) (already |)(on|off) (now|again|already|)"),
    (2, "(the |)[T] (is|was|has been|keeps|are|have been) (broken|flickering|buzzing|on all night|not working|making a noise|too old|really nice|new) (for days|again|)"),
    (2, "(the |)[T] (looks|look|is|are|seems) (lovely|nice|great|perfect|fine|just right|bright enough|good|so pretty) (like that|now|as it is|as they are|today|)"),
    (2, "i (just |already |)(turned|switched|put) (on|off) the [T] (myself|already|a minute ago|)"),
    (1, "i (just |already |)(turned|switched) the [T] (on|off) (myself|already|)"),
    (1, "we (bought|got|put up|installed|ordered) (a |some |)new (lamp|lamps|lights|bulbs|light) (for|in) the [ROOM]"),
    (1, "i (like|love) the [T] (like this|like that|at this level|this colour|this color|this way)"),
    (1, "i (left|forgot) the lights on (at work|in the car|at the office|at my mums|yesterday)"),
    (1, "(the |)[TV] (was|is) (on|broken|too old|showing ads|in the [ROOM]) (all night|again|)"),
    (1, "the kids (are watching|left|were watching) (the |)[TV] (in the [ROOM]|again|on|on all night|)"),
    (1, "<PER> (is|was) in the [ROOM]"),
    # Plans and maybes.
    (1, "i (might|may|will|could|should probably|am going to) (turn|switch) (on|off) the [T] (later|in a bit|tomorrow|at some point)"),
    (1, "i was going to (turn on|turn off|switch on|switch off|dim) the [T] (but its fine|but never mind|but it's ok|)"),
    # I'll do it myself, never mind.
    (2, "(i'll|ill|i will|let me) (do|get|sort) (it|that|them|the [T]) (myself|)"),
    (2, "(i'll|ill|i will|let me) (turn|switch) (on|off) the [T] (myself|)"),
    (1, "(i'll|ill|i will) (turn|switch) (it|them|the [T]) (on|off) (myself|)"),
    (2, "(its|it's|it is) (ok|okay|fine|alright)(,|) (i'll|ill|i will|i can) (do|get|sort) (it|that) (myself|)"),
    (2, "(never mind|nevermind|forget it|leave it|don't worry|dont worry|no worries|don't bother|dont bother)(,|) (i'll|ill|i will|i can) (do|get|sort) it (myself|)"),
    (2, "(never mind|nevermind|forget it|forget about it|don't worry about it|dont worry about it|don't bother|dont bother|no thanks|no thank you|leave it|nothing|nothing thanks)"),
]


# Not commands: questions, chat, statements and overheard speech, things the home cannot do,
# commands for devices that do not exist, and compound or vague requests the model should not guess.
OTHER = [
    (6, "<QUESTION>"),
    (3, "<CHAT>"),
    (2, "(why|how come|when) (is|does|did) the [T] (keep turning (on|off)|so dim|so bright|turn (on|off)|flicker)"),
    (2, "how do (i|you) (turn|switch) (on|off) the [T] (on my phone|manually|from the app|)"),
    (1, "how do (i|you) (make|get) the lights (change colour|change color|dim|work)"),
    (2, "<PRE> (turn|switch|put) (on|off) the <X> " + PLS),
    (1, "<PRE> (turn|switch) the <X> (on|off|up|down)"),
    (2, "<PRE> (open|close|lock|unlock|start|stop|clean|check|fix|empty|fill|run) (the |)<X>"),
    (1, "(and|what about|how about|also) the <X> (too|as well|)"),
    (1, "(the |)<X> (too|as well|please|)"),
    (2, "<PRE> (set|turn) the (heating|thermostat|temperature|oven|aircon|ac) to [L]"),
    (1, "(i|we) (forgot|forgot to buy|keep forgetting) (the |)(milk|eggs|bread|coffee) (again|)"),
    (2, "(my|the) (alarm|alarm clock|phone alarm|shopping list|to do list|morning routine|reminder) (is|was|sounds) (broken|too loud|too quiet|too long|annoying|not working|really loud|so annoying)"),
    # About alarms, reminders and lists without asking for anything.
    (2, "<PRE> how do (you|i) (set|change|turn off|cancel|snooze) (an|the|my) alarm on (a|my|the) (phone|watch|iphone|android|clock)"),
    (1, "(what is|whats|what's) (a|the) (shopping list|to do list|reminder|snooze button|alarm clock) (for|)"),
    (1, "(i|we) (hate|love|keep|never stop) making (lists|to do lists|shopping lists)"),
    (1, "(i|we) (need|should|ought) to make a (shopping |to do |)list (at some point|this week|)"),
    (2, "<PRE> remind me (what|who|how|where|why|when) (the weather is like|his name was|to boil an egg|you said|the capital of peru is|we did last week|that song goes|the film was called)"),
    (1, "the (list of films|guest list|reading list|waiting list|playlist|list of names|price list) (was|is) (long|short|great|ready|too long)"),
    (2, "(the |my |)alarm (went off|rang|didnt go off|did not go off|was going off) (at six|this morning|too early|last night|twice|for ages)"),
    (1, "(i|we) (set|forgot to set|missed|slept through) (my|an|the) alarm (yesterday|last night|this morning|again|)"),
    (1, "(who invented|when was|how does) the alarm clock (invented|work|)"),
    (2, "(the |a |)(burglar alarm|smoke alarm|car alarm|fire alarm) (is going off|keeps beeping|is beeping|went off)"),
    (1, "(i|we) (need|have) to (get up|wake up) (early|late) (tomorrow|today|)"),
    (1, "(i|we) (overslept|snoozed too long|slept in) (again|today|this morning|)"),
    (1, "what (should|can) (i|we) (add to|put on) the (shopping |)list"),
    (1, "(i|we) (bought|got) (milk|eggs|bread|coffee|cheese) (yesterday|this morning|earlier|at the shop)"),
    (2, "<PRE> play (some |)(music|jazz|the radio|my playlist|the beatles|radio 4|a podcast|rock|something relaxing|taylor swift)"),
    (1, "<PRE> (call|text|message|ring) (mum|dad|john|sarah|the office)"),
    (2, "<PRE> (turn|switch) (on|off) the [T] and (turn|switch) (on|off) the [T2]"),
    (1, "<PRE> (turn|switch) the [T] on but (not too bright|keep it dim|make it warm)"),
    (1, "<PRE> make (the [ROOM]|it) (cosy|cozy|romantic|relaxing|feel like (a cafe|christmas|summer)) (in here|)"),
    (1, "<PRE> (i want to|i(m| am) going to) (read|sleep|relax|work|cook|watch a film) (in the [ROOM]|)"),
    (1, "(turn it up|turn it down)"),
    (1, "(ok|okay|yes|yeah|no|nope|sure|alright|fine|cool|great|maybe|hmm|what|huh|sorry)"),
    (1, "(night night|nighty night|night all|nite nite|sleep tight|sweet dreams)"),
    (1, "(stop|shut up|be quiet|stop talking|cancel|go away|thats all|that is all)"),
    (1, "(the end|the end of the film|its over|it's over|finished|all done|im done|game over|the beginning|the middle)"),
    (1, "(what|whats|what is) (the |)(time|weather|news) (in [P] |)(on|last|next) (monday|tuesday|week|year|friday|christmas)"),
    (1, "(what|whats|what is) the time (in|at) [P]"),
    (1, "(set|start) (a |the |)timer"),
    (1, "(i|we) (watched|saw|loved) [A] (last night|yesterday|earlier)"),
    # Talk about TV apps that asks for nothing to be opened: hard negatives for tv_open_app.
    (2, "(i|we) (watched|saw|loved|binged|finished) (something |a film |a show |the new series |)on [A] (last night|yesterday|earlier|at the weekend|)"),
    (2, "(is|was|are) [A] (any good|worth it|free|down|working|expensive|still going|on the tv)"),
    (1, "(how much is|how much does) [A] (cost|a month|)"),
    (1, "(what's|whats|what is) (good|new|on|worth watching) on [A] (tonight|this week|right now|)"),
    (1, "should (i|we) (get|cancel|subscribe to|pay for|keep) [A]"),
    (1, "(i|we) (cancelled|canceled|subscribed to|signed up for|got|pay for) [A] (last month|yesterday|again|)"),
    (1, "(do you|does anyone|do people) (like|use|watch) [A]"),
    (1, "[A] (is|was) (great|rubbish|down|so expensive|really good|terrible) (tonight|today|again|)"),
    (1, "(who owns|who made|when did) [A] (start|come out|)"),
    (2, "(its|it is|it's|im|i am|i'm|we are|we're) (so |really |a bit |too |very |getting |)(cold|hot|warm|freezing|chilly|boiling|stuffy|cool) (in here|today|in the [ROOM]|tonight|)"),
    (1, "(the |)[ROOM] (is|feels|was) (so |really |a bit |too |)(cold|hot|warm|freezing|chilly|stuffy|messy|quiet|nice)"),
    (1, "(the |)(weather|forecast|news) (was|is|looks) (lovely|terrible|awful|great|depressing|nice) (yesterday|today|again|)"),
    (1, "(what|which) [TV] should i buy"),
    (1, "(i|we) (love|like|hate) the [S] (scene|lighting|mode)"),
    (1, "how (many|much) (lights|bulbs) (do i have|are there|does the [ROOM] have)"),
    (1, "(what does|what is) (dimmer|brightness|a scene|kelvin|daylight white|[COL]) mean"),
]


# "Other" too, generated on top from their own random stream (generate.py, EXCEPT_COUNT) so that every other sentence
# stays the same: everything except a room, and "the other rooms" after a command. Several rooms, one call each, which
# the language model works out from the home's rooms (FunctionGemma data v4). Not a command for the named room, and not
# a correction ("the other one"): read as one, "switch everything off but leave the bedroom on" switched the bedroom off.
EXCEPT_OTHER = [
    (3, "<PRE> (turn|switch|put) (off|on) (everything|every light|all the lights|every room|the lights everywhere|all lights) (except|apart from|but|other than|except for|but not) (the |)[ROOM]( and (the |)[ROOM]|) " + PLS),
    (2, "<PRE> (turn|switch) (everything|all the lights|every light|every room) (off|on) (except|apart from|but|other than|except for) (the |)[ROOM]( and (the |)[ROOM]|)"),
    (2, "(everything|all the lights|every light|all|every room|lights) (off|on) (everywhere |)(except|apart from|but|other than|except for|but not) (the |)[ROOM]( and (the |)[ROOM]|)( please|)"),
    (1, "<PRE> (dim|brighten|lower|turn down|turn up) (everything|all the lights|every room|the lights everywhere) (except|apart from|but|other than) (the |)[ROOM]( and (the |)[ROOM]|)"),
    (1, "<PRE> set (everything|all the lights|every room) to [L] (except|apart from|but) (the |)[ROOM]"),
    (1, "<PRE> (switch|turn) everything (off|on) but leave the [ROOM] (on|off)"),
    (1, "(leave|keep) the [ROOM] (on|off) and (turn|switch|put) (everything|all the rest|the rest) (else |)(off|on)"),
    (1, "(except for|apart from) the [ROOM](,|) (turn|switch) (all the lights|everything) (off|on)"),
    (3, "(and |now |)(all |)the (other|remaining) rooms( too| as well| please|)"),
    (2, "(and |now |)(do |)the rest of the (house|lights|rooms|flat|home)( too| as well| please|)"),
    (1, "(same for|now do|and do|do) (all |)the other rooms( too| as well|)"),
    (1, "(and |now |)(everywhere|every other room|all the others|everything) else( too| as well|)"),
]

# "Other" too, generated on top from their own random stream (generate.py, FOOD_SAFETY_COUNT), for the next round
# (iteration 13): food-safety questions, which FunctionGemma answers with `food_safety` from FunctionGemma data v5
# (docs/MODEL-PLAN.md). The command model has no kitchen intent and passes them on; iteration 12 already does
# (FoodSafetyUnderstandingTest), and these keep "fridge", "freezer", "temperature" and "how long" from drifting towards
# a timer, the weather or the lights in later rounds.
_SAFE_FOOD = "(chicken|raw chicken|cooked rice|rice|mince|minced beef|ground beef|burgers|pork|steak|lamb|turkey|salmon|fish|prawns|eggs|leftovers|soup|stew|lasagne|pizza|milk|cheese|yogurt|bacon|ham|sausages|cooked pasta|bread|butter)"
FOOD_SAFETY_OTHER = [
    (3, "how long (does|do|will|can) " + _SAFE_FOOD + " (keep|last|stay good|be ok) in the (fridge|freezer|refrigerator)"),
    (2, "how long can (i|you|we) (keep|store|freeze) " + _SAFE_FOOD + " (in the fridge|in the freezer|for|)"),
    (2, "(is|are) (the |)" + _SAFE_FOOD + " (still ok|still good|safe to eat|ok to eat) after (two|three|four|five) days in the fridge"),
    (2, "(what|which) (temperature|internal temperature) (should|does) " + _SAFE_FOOD + " (be cooked to|need to reach|need to be|have to reach)"),
    (2, "(whats|what's|what is) the safe (temperature|internal temperature|cooking temperature) for " + _SAFE_FOOD),
    # Terse ones: iteration 12 reads "safe temperature for chicken" and "pork temperature" as the weather, the food as a place.
    (3, "(safe |cooking |internal |minimum |core |)(temperature|temp) (for|of) (a |the |)" + _SAFE_FOOD + " (please|)"),
    (2, "(the |)" + _SAFE_FOOD + " (temperature|internal temperature|cooking temperature|safe temperature|temp)"),
    (2, "is it (safe|ok|okay) to (reheat|refreeze|freeze|eat) " + _SAFE_FOOD + " (that was left out|from yesterday|again|twice|that's a bit pink|)"),
    (2, "(can|should) (i|you|we) (leave|keep) (the |)" + _SAFE_FOOD + " out (overnight|all day|for a few hours|on the counter|)"),
    (1, "how long can " + _SAFE_FOOD + " (sit|stay|be left) out (of the fridge|at room temperature|)"),
    (1, "how (hot|warm) should (the |)" + _SAFE_FOOD + " be (when reheated|inside|in the middle|when its done)"),
    (1, "(can|could) (i|you|we) freeze (the |)" + _SAFE_FOOD + " (again|after cooking|once its cooked|)"),
    (1, "how do (i|you) know (when|if) (the |)" + _SAFE_FOOD + " (is|are) (cooked|done|safe|cooked through|off)"),
]

# "Nothing" too, generated on top from their own random stream (generate.py, REMARK_COUNT) for iteration 13: remarks,
# observations, complaints about another time and refused or reported wishes about the lights, the TV and other devices.
# Iteration 12 acted on them (docs/MODEL-PLAN.md, the 28 November re-score: a remark about a dark room turned its lights
# up). A complaint about now with "too" stays a request ("it's too dark in the X", "the X is way too bright", in
# lights_brighter and lights_dimmer); these say when, how often, whose wish or that it was refused.
_WHEN = "(in the evenings|in the mornings|by four|after lunch|at this time of year|in winter|in summer|most of the day|these days|when it rains|first thing|after dark|on sunny days|every afternoon)"
_PAST = "(last night|yesterday|earlier|this morning|all week|at the party|when we moved in|on sunday|over christmas|this afternoon)"
_NO = "(but i said no|but no|but i said not tonight|but we're not doing that|and i said no|but i'm not changing it|but it's fine as it is|but i'm leaving it|no chance|but not tonight)"
REMARKS = [
    # Observations: when, how often, in the past, or with a tag.
    (3, "it(s| is) (always |usually |often |so |really |)(dark|gloomy|dim|bright) in the [ROOM] " + _WHEN),
    (2, "it (was|got|gets|has been|always gets|used to be|went) (so |really |very |pretty |quite |)(dark|gloomy|dim|bright) in the [ROOM] (" + _PAST[1:-1] + "|" + _WHEN[1:-1] + ")"),
    (3, "(the |)[T] (is|are|gets|get|looks|look) (so |really |very |quite |)(bright|dark|dim|gloomy) " + _WHEN),
    (2, "(the |)[T] (was|were|has been|have been|used to be|looked|seemed) (so |really |very |quite |)(bright|dark|dim|gloomy) (" + _PAST[1:-1] + "|)"),
    (1, "(the |)[T] (is|are) (so |really |)(bright|dim|dark)(,|) (isn't it|aren't they|don't you think|right|huh|eh)"),
    (1, "(the |)[T] (is|are) (lovely and|nice and|beautifully|perfectly|so nicely) (bright|dim|cosy|warm|soft)"),
    (1, "the sun (makes|gets) the [ROOM] (so |really |)(bright|warm|glary) " + _WHEN),
    (1, "(the |)[T] (has|have) been (so |really |)(dim|dark|gloomy|bright) since (we moved it|we changed the bulb|the power cut|last week|the summer)"),
    (2, "(why|how come) (is|are) the [T] (always|still|) so (dim|dark|bright|gloomy) (lately|these days|at night|in the mornings|today|now|)"),
    (1, "(why|how come) does the [ROOM] (always |)(get|look|feel) so (dark|dim|bright|gloomy) (in the evenings|at night|lately|in winter|)"),
    # Wishes of other people, reported or refused.
    (3, "<PER> (wants|wanted|would like|asked for|keeps asking for|is begging for|keeps wanting) the [T] [COL] (" + _NO[1:-1] + "|)"),
    (2, "<PER> (likes|loves|prefers|hates) the [T] [COL]"),
    (2, "<PER> (likes|prefers|loves) the [T] (really |nice and |quite |)(dim|bright|low|warm|cosy|dark)"),
    (2, "<PER> (wants|wanted|would like) the [T] (brighter|dimmer|on|off|darker|warmer|cooler) " + _NO),
    (1, "(someone|<PER>) (keeps|kept) (turning|making|setting) the [T] [COL]"),
    (2, "the kids (want|wanted) the [TV] on (but it's bedtime|but no|but i said no|before school|all day|during dinner)"),
    (2, "<PER> (wants|wanted|likes) the [TV] (louder|on|really loud|up loud|on all the time|on in the morning) (" + _NO[1:-1] + "|)"),
    (1, "<PER> (wants|wanted) the <X> (on|off|up|down) (but i said no|but it's freezing|but it's too late|but no)"),
    # Refused: "I wouldn't", "I'd leave".
    (1, "i (wouldn't|would not|wouldnt|won't|shouldn't|would never|wouldn't ever) (turn|switch) (off|on) the [TV] (yet|just yet|if i were you|during the match|right now|)"),
    (1, "i(d| would|'d) (leave|keep) the [T] (as it is|as they are|on|off|alone|like that) (if i were you|for now|)"),
    # On all night, left on, running.
    (2, "(the |)[T] (was|were|has been|have been|stayed) (on|left on) (all night|the whole night|all day|since this morning|all weekend|for hours) (again|)"),
    (1, "(someone|<PER>) left the [T] on (all night|all day|again|for hours|all weekend)"),
    (2, "(the |)[TV] (was|has been|stayed) on (all night|all day|since this morning|for hours|all evening|all afternoon) (again|)"),
    (1, "(the |)<X> (was|has been|stayed|is) (on|running|left on) (all night|all day|for hours|since this morning) (again|)"),
    (1, "(the |)<X> (is|was) so (loud|noisy|slow|hot)"),
]

# "Other" too, generated on top from their own random stream (generate.py, TV_OTHER_COUNT) for iteration 14: questions
# about what the TV is doing and searches on the TV, which FunctionGemma answers with `tv_status` and `search_tv` from
# data v7 (docs/TV.md, "Search on the TV, and what's on it"). Iteration 13 read "what's on the tv" as the shopping list
# (the list templates' optional "list"), "search for the bear on the tv" as opening an app called "bear", and "search on
# the tv" as switching it on. <Q> is what is searched for: a title, a name or a topic, never labelled. Questions about
# the lights stay `home_status`, and "is the tv on" with it; "put netflix on" stays `tv_open_app`.
TV_OTHER = [
    # What the TV is doing.
    (4, "<PRE> (whats|what's|what is) on (the |)[TV] (right now|at the moment|now|tonight|this evening|)"),
    (2, "<PRE> (whats|what's|what is) (playing|showing) (on the [TV]|on [TV]|right now|at the moment|)"),
    (2, "<PRE> what (is|s|'s) the [TV] (showing|playing|doing|on) (right now|at the moment|now|)"),
    (2, "<PRE> what (am i|are we|are the kids|is everyone|is she|is he) watching (right now|at the moment|on the [TV]|)"),
    (2, "<PRE> (which|what) (app|channel|show|programme|program|film|movie|episode) is (on|playing|open|showing|this) (on the [TV]|right now|at the moment|)"),
    (1, "<PRE> is (anything|something) (playing|on|showing) (on the [TV]|right now|)"),
    (1, "<PRE> is the [TV] (playing anything|paused|showing anything|doing anything|still playing|playing)"),
    (1, "<PRE> (tell me|can you tell me|do you know) what(s| is|'s) (on|playing|showing) (on the [TV]|on [TV]|)"),
    (1, "<PRE> (whats|what's|what is) the [TV] (up to|showing us|on about)"),
    # Searches on the TV, in an app or the whole TV.
    (3, "<PRE> (search|look|search for|look for|look up|find) <Q> on (the |)[TV] " + PLS),
    (3, "<PRE> search (the |)[TV] for <Q> " + PLS),
    (3, "<PRE> (search|search on|search in|look on|look in) [A] for <Q> " + PLS),
    (3, "<PRE> (find|look up|look for|search for) <Q> (on|in) [A] " + PLS),
    (1, "<PRE> (open|go to|launch|put on) [A] and (search|look) for <Q>"),
    (2, "<PRE> (search|look) for <Q> (on the [TV]|on [A]|in [A]|)"),
    (2, "<PRE> (search|do a search|start a search|open (the |)search|open the search|bring up (the |)search) (on|in) (the |)[TV] " + PLS),
    (1, "<PRE> search (the |)[TV] (please|)"),
    (1, "<PRE> (find|show) me (films|movies|shows|programmes|something|anything|episodes) (with|about|starring|by) <Q> (on the [TV]|on [A]|)"),
    (1, "<PRE> (type|put|enter) <Q> (in|into) the (search|search box|search bar) (on the [TV]|)"),
    (1, "<PRE> (can you |)(find|search for|look for) <Q> (for me |)on (netflix|youtube|the [TV]|[A])"),
    (1, "<PRE> play <Q> on [A]"),
]
# What is searched for (<Q>): titles, names and topics, none of them an app or a light.
TV_QUERIES = """the bear|stranger things|the crown|bluey|peppa pig|the office|friends|breaking bad|planet earth|david attenborough|
cat videos|cooking videos|football highlights|taylor swift|baking shows|christmas films|horror movies|a comedy|comedies|
the last of us|squid game|wednesday|the great british bake off|match of the day|yoga for beginners|lofi music|
true crime documentaries|tom hanks|studio ghibli|spirited away|the lion king|frozen|dune|oppenheimer|succession|the simpsons|
top gear|gardeners world|cartoons|nature documentaries|jazz concerts|how to fix a tap|lego videos|minecraft|dinosaurs|
f1 highlights|wimbledon|bridgerton|the witcher|doctor who|line of duty|mr bean|paw patrol|sherlock|the mandalorian|
severance|ted lasso|gilmore girls|attack on titan|one piece|harry potter|star wars|marvel films|keanu reeves|
meryl streep|world cup goals|kids films|bedtime stories|piano music|rain sounds|the masked singer|love island|
the traitors|downton abbey|the boys|house of the dragon|slow horses|dogs|space documentaries""".replace("\n", "").split("|")

# Openers of a correction: "no, I meant the bedroom".
OOPS = ["no", "no", "nope", "no no", "sorry", "oops", "whoops", "actually", "wait", "hang on", "no sorry", "sorry no",
        "my mistake", "my bad", "no wait", "ah no"]
NEG = ["dont", "don't", "don't", "do not", "please don't", "please dont", "please do not", "never", "no don't",
       "no, don't", "but don't", "just don't"]
# Someone else in the room addressed by name, and people a request is passed on to.
VOCATIVES = ["tom", "sarah", "mum", "dad", "john", "anna", "emma", "jack", "sam", "lily", "honey", "darling", "love",
             "sweetheart", "babe", "kids", "guys", "boys", "girls", "grandma", "grandad", "ben", "chloe", "oliver"]
PEOPLE_TO_ASK = ["your dad", "your mum", "your brother", "your sister", "dad", "mum", "tom", "sarah", "grandma",
                 "the kids", "your father", "your mother"]

PRE = ["", "", "", "", "", "please", "can you", "could you", "would you", "will you", "hey", "ok", "okay",
       "i want you to", "id like you to", "go ahead and", "just", "can you please", "could you please", "please can you",
       "hey can you", "um", "uh", "so", "right", "alright", "ok so", "now", "quickly", "hey computer", "computer",
       "jarvis", "hello house", "would you mind", "do me a favour and", "hi", "yo", "oh and", "actually", "and"]
POST = ["", "please", "thanks", "thank you", "for me", "now", "cheers", "mate", "right now", "if you can"]

# A scene named after a device (the owner's scene "TV"): always with "scene" or "mode", since "put on the tv" is
# the TV. generate.py adds these, and the lights intents' sentences again with names like "the tv lights"
# (names.DEVICE_NAMES), on top of the sentences above, so those stay as they were.
DEVICE_SCENES = [
    (3, "<PRE> (activate|start|run|set|enable|put on|launch|trigger|load|apply|go to|switch to|change to|use) (the |)[SD] (scene|mode) " + PLS),
    (2, "(the |)[SD] (scene|mode) (please|now|)"),
    (1, "<PRE> (turn|switch|put) on the [SD] (scene|mode)"),
    (1, "<PRE> (set|change) the (scene|lighting|lights) to (the |)[SD] (scene|mode|)"),
]

OTHER_DEVICES = """oven|kettle|heating|heater|fan|radiator|dishwasher|washing machine|dryer|tumble dryer|coffee machine|
coffee maker|toaster|microwave|sprinklers|sprinkler|alarm system|burglar alarm|air conditioning|aircon|ac|blinds|curtains|
shutters|door|front door|back door|garage door|gate|window|windows|music|radio|speaker|vacuum|hoover|robot vacuum|
roomba|hot tub|pool pump|boiler|hot water|shower|tap|iron|hair dryer|computer|laptop|printer|router|wifi|playstation|
xbox|projector|car|engine|dehumidifier|humidifier|air purifier|fridge|freezer|extractor fan|cooker hood|stove|hob|
fireplace|fire|log burner|electric blanket|towel rail|underfloor heating|doorbell|camera|cameras|security camera|
lock|locks|smart plug|socket|alexa|siri|phone|tablet|screen|ipad""".replace("\n", "").split("|")

QUESTIONS = [
    "what is the capital of (france|peru|japan|canada|australia|kenya|norway)",
    "who (wrote|painted|invented|discovered|directed) (hamlet|the mona lisa|the telephone|penicillin|jaws|don quixote|the lightbulb)",
    "how (many|much) (grams are in an ounce|days are in a year|people live in london|is a pint in litres|does a tesla cost)",
    "how (far|tall|old|big|deep|long) is (the moon|mount everest|the eiffel tower|the earth|the ocean|the nile)",
    "what is (two plus two|the square root of 64|ten times seven|15 percent of 80|a black hole|the meaning of life|love|photosynthesis)",
    "(tell me|do you know) (a joke|a story|a fun fact|something interesting|a riddle|about dinosaurs)",
    "(how do i|how do you|how can i) (make pancakes|boil an egg|tie a tie|fix a puncture|bake bread|get rid of ants|learn french|turn off notifications on my phone)",
    "(what should i|what can i) (cook tonight|watch tonight|get my mum for her birthday|do this weekend|make for dinner)",
    "(why is|why are) (the sky blue|cats scared of cucumbers|bananas curved|my plants dying|flights so expensive)",
    "(when|where|what time) (is|does|did) (the next bus|the match|christmas|the shop open|the sun set|easter this year)",
    "who (won|is playing|scored) (the football|the match|the game|wimbledon|the election) (last night|today|yesterday|)",
    "(what|whats) (a good|the best) (recipe for|film about|book about|way to) (lasagne|space|learning|relax|curry)",
    "(can you|could you) (help me with my homework|spell necessary|translate hello into spanish|recommend a film|sing a song)",
    "(is|are) (tomatoes a fruit|whales mammals|dogs allowed in the park|you a robot|you listening)",
    "(convert|what is) (ten miles|five kilos|a hundred fahrenheit|three cups) (in|to) (kilometres|pounds|celsius|grams)",
    "(how|what) (are you|is your name|can you do|do you do|do you think)",
    "(define|what does) (serendipity|ubiquitous|ephemeral|onomatopoeia) (mean|)",
    "how do you spell (rhythm|restaurant|bureaucracy)",
    "(what|which) (year|day) (did|was) (the war end|the moon landing|world war two start)",
]
CHAT = [
    "(hello|hi|hey|hiya|good morning|good evening|good night|morning|evening) (there|computer|house|)",
    "(thanks|thank you|cheers|ta|nice one|lovely|perfect|great|brilliant|awesome) (very much|so much|thats great|)",
    "(i(m| am)|we(re| are)) (home|back|tired|hungry|bored|cold|leaving|off to bed|going out|going to bed|so tired)",
    "(i love you|you(re| are) (great|funny|useless|clever|annoying)|well done|good job|bad bot)",
    "(how(s| is) it going|whats up|what(s| is) new|how are you (today|doing|))",
    "(goodbye|bye|see you|see you later|good night|night night|later)",
    "(that(s| is) (all|it|enough|fine|wrong|not what i asked|not right)|no that(s| is) wrong|not now|wait|hold on|one second)",
    "(the dog|the cat|my son|the baby|dinner|the pizza) (is|was) (hungry|asleep|ready|outside|late|great)",
    "(it(s| is)|it was) (cold|hot|lovely|raining|nice|freezing) (in here|outside|today|yesterday|)",
    "(we|i) (should|could|might) (go out|get a takeaway|watch a film|paint the hall|buy new lights) (tonight|later|this weekend|)",
    "(can you hear me|are you there|are you awake|are you on|hello are you working)",
    "(what was that|say that again|repeat that|pardon|sorry what)",
]
