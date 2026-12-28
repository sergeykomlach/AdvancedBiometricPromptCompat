using System.Globalization;
using SigStat.Common;
using SigStat.Common.Model;
using SigStat.Common.PipelineItems.Classifiers;
using SigStat.Common.PipelineItems.Transforms.Preprocessing;

// The wire protocol uses numeric sample indices. Never send writer names, labels
// or test outcomes to a classifier. Give each pipeline its own mutable copy.
CultureInfo.CurrentCulture = CultureInfo.InvariantCulture;
var samples = new List<(List<double> X, List<double> Y, List<double> Time)>();
var x = FeatureDescriptor.Get<List<double>>("InkX");
var y = FeatureDescriptor.Get<List<double>>("InkY");
var time = FeatureDescriptor.Get<List<double>>("InkTime");

Signature Capture(int index, bool reference)
{
    var signature = new Signature
    {
        ID = index.ToString(),
        Signer = new Signer { ID = "profile" },
        Origin = reference ? Origin.Genuine : Origin.Unknown
    };
    signature.SetFeature(x, samples[index].X.ToList());
    signature.SetFeature(y, samples[index].Y.ToList());
    signature.SetFeature(time, samples[index].Time.ToList());
    return signature;
}

Verifier Train(int[] references, bool neighbors)
{
    var channels = new List<FeatureDescriptor> { x, y, time };
    var verifier = new Verifier
    {
        Classifier = neighbors
            ? new OneClassNearestNeighborClassifier { Features = channels }
            : new DtwClassifier { Features = channels }
    };
    verifier.Pipeline.Add(new ZNormalization { InputFeature = x, OutputFeature = x });
    verifier.Pipeline.Add(new ZNormalization { InputFeature = y, OutputFeature = y });
    verifier.Pipeline.Add(new ZNormalization { InputFeature = time, OutputFeature = time });
    verifier.Train(references.Select(id => Capture(id, true)).ToList());
    return verifier;
}

var size = int.Parse(Console.ReadLine()!);
if (size is < 4 or > 20000) throw new InvalidDataException();
for (int i = 0; i < size; i++)
{
    var values = Console.ReadLine()!.Split(' ').Select(double.Parse).ToArray();
    if (values.Length is < 6 or > 6144 || values.Length % 3 != 0 || !values.All(double.IsFinite))
        throw new InvalidDataException();
    List<double> Channel(int offset) => values.Where((_, j) => j % 3 == offset).ToList();
    samples.Add((Channel(0), Channel(1), Channel(2)));
}

while (Console.ReadLine() is string line)
{
    var ids = line.Split(' ').Select(int.Parse).ToArray();
    if (ids.Length < 4 || ids.Distinct().Count() != ids.Length) throw new InvalidDataException();
    var dtw = Train(ids[..3], false);
    var nearest = Train(ids[..3], true);
    foreach (int id in ids.Skip(3))
    {
        var distanceScore = dtw.Test(Capture(id, false));
        var neighborScore = nearest.Test(Capture(id, false));
        if (!double.IsFinite(distanceScore) || !double.IsFinite(neighborScore)) throw new InvalidDataException();
        Console.WriteLine($"{ids[0]} {id} {distanceScore:R} {neighborScore:R}");
    }
}
