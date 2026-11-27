"""Random names and values for the generator: rooms, lights, scenes, apps, places, numbers, durations.

Names are deliberately varied (ordinary, unusual, possessive, numbered and made-up words) so the
model learns *where* a name sits in a sentence rather than which names exist. Each list is split
into a training part and a held-out part (``split``) so validation measures unseen names.
"""
import random

ROOMS = """kitchen|living room|lounge|sitting room|family room|den|snug|study|office|home office|nursery|kids room|
playroom|bathroom|ensuite|en suite|shower room|toilet|cloakroom|hall|hallway|entrance|entryway|landing|stairs|staircase|
porch|garage|garden|back garden|front garden|patio|terrace|balcony|deck|utility room|utility|laundry|laundry room|pantry|
cellar|basement|attic|loft|conservatory|sunroom|dining room|dining area|breakfast room|master bedroom|main bedroom|
bedroom|guest room|guest bedroom|spare room|games room|library|music room|gym|workshop|studio|mudroom|boot room|
front room|back room|annex|granny flat|wine cellar|walk in wardrobe|dressing room|corridor|upstairs hall|
downstairs toilet|upstairs bathroom|kids bathroom|second bedroom|third bedroom|bedroom two|bedroom 3|room 4|
emma's room|jack's room|the boys room|girls room|lily's bedroom|sam's office|mum's study|dad's den|granny's room|
tv room|cinema room|media room|reading nook|craft room|sewing room|piano room|server room|garden room|summer house|
shed|driveway|front door|back door|side passage|courtyard|pool house|sauna|kitchenette|open plan|great room|
chill zone|zen den|the cave|the pod|the nest|the hub|the loft space|rumpus room|orangery|scullery|larder|vestibule|
mezzanine|gallery|atrium|foyer|parlour|parlor|drawing room|morning room|salon|wet room|plant room|boiler room""".replace("\n", "").split("|")

FIXTURES = """light|lights|lamp|lamps|ceiling light|ceiling lights|pendant|pendants|spots|spotlights|downlights|downlighters|
strip|led strip|light strip|chandelier|sconce|sconces|wall light|wall lights|floor lamp|desk lamp|table lamp|bedside lamp|
reading light|reading lamp|uplighter|fairy lights|string lights|cabinet lights|under cabinet lights|mirror light|
night light|lantern|bulb|globe|track lights|island|island lights|plinth lights|step lights|bollards|flood light|
spot|panel|ceiling|ceiling fan light|tube|lightbox|neon sign|lava lamp|arc lamp|tripod lamp|picture light""".replace("\n", "").split("|")

ADJ = """big|small|little|left|right|front|back|top|bottom|north|south|east|west|corner|window|door|sofa|couch|
bed|desk|shelf|bookcase|piano|tv|mirror|vanity|cooker|sink|bar|tall|round|old|new|red|blue|green|gold|white|brass|
glass|paper|copper|rattan|wooden|vintage|retro|art deco|moroccan|japanese|ikea|hue|outdoor|indoor|main|accent|
mood|ambient|feature|bright|soft|warm|cosy|cozy|grandma's|alex's|my|our""".replace("\n", "").split("|")

GROUPS = """downstairs|upstairs|ground floor|first floor|second floor|top floor|outside|outdoor|indoors|inside|garden lights|
all spots|living area|bedrooms|bathrooms|front of house|back of house|east wing|west wing|main floor|lower level|
upper level|exterior|perimeter|common areas|kids rooms|night path|security lights|christmas lights|accent lights|
basement level|loft level|annex lights|everything downstairs|whole ground floor""".replace("\n", "").split("|")

SCENES = """movie night|movie time|movie|cinema|dinner|dinner party|dinner time|relax|relaxing|chill|chill out|reading|
read|focus|concentrate|work|working|bright|energise|energize|nightlight|night light|night|night time|goodnight|
good night|morning|good morning|wake up|evening|sunset|sunrise|romantic|date night|party|party time|disco|gaming|
game night|tv time|cosy|cozy|cosy night|cozy evening|candlelight|candle light|soft|dim|dimmed|all bright|cleaning|
cooking|breakfast|lunch|brunch|tea time|bath time|bedtime|story time|homework|yoga|meditation|spa|christmas|halloween|
holiday|away|vacation|welcome home|arrive home|leaving|nap|siesta|late night|midnight|after dark|golden hour|
arctic|tropical|ocean|forest|savanna|aurora|lava|ember|velvet|neon|lounge|jazz|concert|presentation|
movie marathon|sunday morning|lazy sunday|rainy day|winter evening|summer night""".replace("\n", "").split("|")

# Rooms, light groups and scenes named after a device in them: the owner's group "TV" is the lights in the
# TV area, and their scene "TV" too. In a lights request such a name always has a light or room word after it
# ("the tv lights", "the tv area"), in a scene request "scene" or "mode" ("the tv scene"); said on its own,
# "the tv" is the TV (the device slot) and "the fan" another device ("other"). Never held out: the owner's
# own name has to be trained on.
DEVICE_NAMES = "tv|tv|tv|tv|tv|tv|telly|television|fan|computer|projector|radio|speaker|playstation|xbox".split("|")

APPS = """netflix|youtube|prime video|amazon prime|prime|disney plus|disney|spotify|plex|kodi""".split("|")

PLACES = """paris|london|new york|berlin|madrid|rome|lisbon|dublin|edinburgh|glasgow|manchester|liverpool|leeds|bristol|
cardiff|belfast|oxford|cambridge|brighton|york|bath|tokyo|osaka|sydney|melbourne|auckland|toronto|vancouver|montreal|
chicago|boston|seattle|san francisco|los angeles|miami|denver|austin|dallas|houston|new orleans|las vegas|phoenix|
mexico city|buenos aires|sao paulo|rio|lima|bogota|cape town|johannesburg|nairobi|cairo|marrakech|istanbul|athens|
vienna|prague|budapest|warsaw|krakow|amsterdam|rotterdam|brussels|antwerp|zurich|geneva|munich|hamburg|frankfurt|
cologne|copenhagen|stockholm|oslo|helsinki|reykjavik|moscow|dubai|doha|mumbai|delhi|bangalore|singapore|bangkok|
hanoi|hong kong|shanghai|beijing|seoul|manila|jakarta|bali|perth|brisbane|adelaide|hobart|wellington|honolulu|
anchorage|nice|lyon|marseille|bordeaux|seville|valencia|barcelona|porto|florence|venice|milan|naples|palermo|split|
dubrovnik|tenerife|majorca|ibiza|cornwall|devon|the lake district|snowdonia|the highlands|aberdeen|inverness|norwich|
nottingham|sheffield|newcastle|hull|exeter|plymouth|swansea|chester|durham|kyoto|lagos|accra|tunis|tbilisi""".replace("\n", "").split("|")

LABELS = """pasta|eggs|egg|rice|pizza|tea|coffee|cake|bread|oven|laundry|washing|potatoes|chicken|roast|steak|
cookies|biscuits|homework|nap|break|workout|plank|meditation|parking|meeting|call|kids|bath|bedtime|
noodles|soup|veg|vegetables|beans|turkey|fish|salmon|brownies|muffins|kettle|tea bag|face mask|hair dye|
yoga|stretch|pomodoro|study|reading|piano practice|teeth|dog|cat food|dough|bread dough|jam|lasagne""".replace("\n", "").split("|")

PEOPLE = "my wife|my husband|my mum|my dad|the kids|my son|my daughter|john|sarah|she|he|they|my friend|the neighbour|my partner|tom|anna|grandma".split("|")

COLORS = "red|green|blue|yellow|orange|purple|violet|pink|magenta|cyan|turquoise|teal|white|amber|lime|gold".split("|")
WHITES = ("warm|warm white|soft white|neutral|neutral white|cool|cool white|cold|cold white|daylight|candle|candlelight|"
          "warmer|cooler|colder|a warmer white|a cooler white|warm light|cool light|daylight white").split("|")

# Words a speech recogniser has produced for one another, and nonsense syllables for made-up names.
SYLL = "ka|zo|ri|lum|bra|nex|tor|vel|qui|mo|sa|fen|dal|gri|pho|ul|tra|bel|cor|wix|yan|ost|pim|ra|lo|ne|vi|sha|ko|gu".split("|")


def nonce(rng):
    return "".join(rng.choice(SYLL) for _ in range(rng.choice([2, 2, 3])))


# The names most homes use are always trained on; only the rest is split off for validation.
COMMON = {"kitchen", "living room", "lounge", "bedroom", "bathroom", "hall", "hallway", "dining room", "office", "study",
          "landing", "garden", "nursery", "kids room", "guest room", "master bedroom", "porch", "stairs", "utility room",
          "light", "lights", "lamp", "lamps", "ceiling light", "floor lamp", "desk lamp", "bedside lamp", "spots",
          "pendant", "downlights", "movie night", "movie time", "dinner", "relax", "reading", "bedtime", "focus",
          "goodnight", "good night", "morning", "evening", "party", "romantic", "london", "paris", "new york"}
COMMON_ROOMS = sorted(x for x in COMMON if x in ROOMS)


def split(items, seed, held=0.15):
    """Returns (train, heldout) parts of a name list, the same split on every run."""
    r = random.Random(seed)
    always = sorted(set(items) & COMMON)
    items = sorted(set(items) - COMMON)
    r.shuffle(items)
    n = max(1, int(len(items) * held))
    return always + items[n:], items[:n]


UNITS = ["zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
         "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"]
TENS = ["", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"]


def number_words(n):
    if n < 20:
        return UNITS[n]
    if n < 100:
        return TENS[n // 10] + ("" if n % 10 == 0 else " " + UNITS[n % 10])
    if n == 100:
        return "a hundred" if random.random() < 0.5 else "one hundred"
    return str(n)


def number(rng, n):
    """A number as a speech recogniser might write it: digits or words."""
    return str(n) if rng.random() < 0.55 else number_words(n)


def percent(rng, lo=1, hi=100, words=True):
    n = rng.choice([rng.randint(lo, hi), rng.choice([10, 20, 25, 30, 40, 50, 60, 70, 75, 80, 90, 100])])
    n = max(lo, min(hi, n))
    base = number(rng, n)
    suffix = rng.choice(["", "", " percent", " percent", "%", " per cent", " %"]) if words else ""
    if suffix == "%" or suffix == " %":
        base = str(n)
    return base + suffix


LEVEL_WORDS = ["full", "full brightness", "max", "maximum", "half", "half brightness", "a quarter", "a third",
               "three quarters", "minimum", "low", "lowest", "the lowest", "the max", "the brightest", "fifty fifty"]


def duration(rng):
    unit = rng.choice(["minute", "minute", "minute", "second", "hour"])
    shorten = {"minute": ["min", "mins"], "second": ["sec", "secs"], "hour": ["hr", "hrs"]}
    k = rng.random()
    if k < 0.12:
        return rng.choice(["an hour", "a minute", "half an hour", "an hour and a half", "a minute and a half",
                           "a quarter of an hour", "quarter of an hour", "half a minute", "thirty seconds",
                           "one hour", "a couple of minutes", "two hours", "ninety minutes", "a half hour"])
    if k < 0.22:
        h = rng.randint(1, 3)
        m = rng.choice([5, 10, 15, 20, 30, 45])
        return f"{number(rng, h)} hour{'s' if h > 1 else ''} (and )".replace("(and )", rng.choice(["and ", ""])) + \
            f"{number(rng, m)} minute{'s' if m > 1 else ''}"
    if k < 0.3:
        m = rng.randint(1, 10)
        s = rng.choice([10, 15, 20, 30, 45])
        return f"{number(rng, m)} minute{'s' if m > 1 else ''} {rng.choice(['and ', ''])}{number(rng, s)} seconds"
    if k < 0.36:
        n = rng.randint(1, 5)
        return f"{number(rng, n)} and a half {unit}s"
    hi = {"minute": 90, "second": 90, "hour": 5}[unit]
    n = rng.randint(1, hi)
    if rng.random() < 0.5:
        n = rng.choice([1, 2, 3, 5, 10, 15, 20, 25, 30, 40, 45, 60]) if unit != "hour" else rng.randint(1, 3)
    word = unit + ("s" if n != 1 else "")
    if rng.random() < 0.15:
        word = rng.choice(shorten[unit])
    return f"{number(rng, n)} {word}"


def duration_adjective(rng):
    """For "a ten minute timer": singular unit."""
    unit = rng.choice(["minute", "minute", "second", "hour"])
    n = rng.choice([1, 2, 3, 4, 5, 6, 8, 10, 12, 15, 20, 25, 30, 45, 90]) if unit != "hour" else rng.randint(1, 3)
    return f"{number(rng, n)} {unit}"


def clock_time(rng):
    h = rng.randint(1, 12)
    m = rng.choice([0, 0, 15, 30, 45, 5, 10, 20, 40, 50])
    k = rng.random()
    if k < 0.3:
        t = f"{h}:{m:02d}" if m else str(h)
    elif k < 0.6:
        t = number_words(h) + ("" if m == 0 else " " + (("oh " + number_words(m)) if m < 10 else number_words(m)))
    elif k < 0.75:
        t = {15: "quarter past ", 30: "half past ", 45: "quarter to "}.get(m, "") + number_words(h if m != 45 else h % 12 + 1)
    else:
        t = number_words(h) + " o'clock"
    return t + rng.choice(["", "", " am", " pm", " in the morning", " tonight", " a.m.", " p.m."])
