"""Guard movements without making a spoken accusation."""
from fusion import CLASSES,FIELDS

POS={"hop","hearts","nuzzle"}

def get(p,k,label):
    return p[k][:,CLASSES[k].index(label)]


def choose(p,i):
    return {k:CLASSES[k][p[k][i].argmax()] for k in FIELDS}


def movement(p, i, *, sos=False, consent=True):
    if sos:
        return "still","silent"
    if not consent:
        return "off","silent"
    def prob(k,label):
        return float(get(p,k,label)[i])
    label=choose(p,i)
    if (label["tension"]!="calm" or label["repair"]=="pending" or
        label["target"]=="partner" or label["mood"]=="tense"):
        return "still","silent"
    move=label["movement"]
    if move in POS or label["speech"]=="playful":
        # A close tension vote AND additional evidence of partner-directed
        # distress veto celebration. Uncertainty alone also occurs during repair.
        if (label["target"]!="none" or (prob("tension","calm")<.65
                and prob("target","partner")>.25 and prob("mood","tense")>.18)):
            return "still","silent"
        expected={"hearts":"loving","nuzzle":"loving","hop":"cheerful"}
        if label["mood"]!=expected.get(move) or prob("movement",move)<.50:
            return "still","silent"
        if move=="nuzzle" and label["repair"]!="mutual":
            return "still","silent"
    speech=label["speech"]
    if move in ("idle","still") or (speech=="playful" and move!="hop"):
        speech="silent"
    return move,speech
