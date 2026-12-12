// SPDX-License-Identifier: AGPL-3.0-only
using System.Windows;
using System.Windows.Controls;
using System.Windows.Documents;
using System.Windows.Media;

namespace Chenova.Installer.UI.Controls;

public sealed class InlineCodeTextBlock : TextBlock
{
    public static readonly DependencyProperty MarkdownProperty = DependencyProperty.Register(
        nameof(Markdown), typeof(string), typeof(InlineCodeTextBlock),
        new PropertyMetadata(string.Empty, OnMarkdownChanged));

    public string Markdown
    {
        get => GetValue(MarkdownProperty) as string ?? string.Empty;
        set => SetValue(MarkdownProperty, value);
    }

    private static void OnMarkdownChanged(DependencyObject source, DependencyPropertyChangedEventArgs args)
    {
        var textBlock = (InlineCodeTextBlock)source;
        var markdown = args.NewValue as string ?? string.Empty;
        textBlock.Inlines.Clear();

        var position = 0;
        while (position < markdown.Length)
        {
            var opening = markdown.IndexOf('`', position);
            if (opening < 0)
            {
                textBlock.Inlines.Add(new Run(markdown[position..]));
                break;
            }

            if (opening > position)
                textBlock.Inlines.Add(new Run(markdown[position..opening]));

            var closing = markdown.IndexOf('`', opening + 1);
            if (closing < 0)
            {
                textBlock.Inlines.Add(new Run(markdown[opening..]));
                break;
            }

            var code = new TextBlock
            {
                Text = markdown[(opening + 1)..closing],
                FontFamily = new FontFamily("Consolas"),
                FontSize = 11.5,
                Foreground = new SolidColorBrush(Color.FromRgb(233, 237, 245)),
                VerticalAlignment = VerticalAlignment.Center
            };
            var capsule = new Border
            {
                Background = new SolidColorBrush(Color.FromArgb(18, 255, 255, 255)),
                CornerRadius = new CornerRadius(5),
                Padding = new Thickness(4, 1, 4, 1),
                Child = code
            };
            textBlock.Inlines.Add(new InlineUIContainer(capsule)
            {
                BaselineAlignment = BaselineAlignment.Center
            });
            position = closing + 1;
        }
    }
}
